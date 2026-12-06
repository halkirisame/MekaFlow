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
import mezz.jei.api.recipe.IFocusFactory;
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
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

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
    /** The crafting grid hands back each item's crafting remainder (a water bucket leaves an empty bucket). */
    private static final String CRAFTING_GRID_CATEGORY = "minecraft:crafting";
    private static final Method SLOT_GET_TAG_KEY = resolveMethod(IRecipeSlotView.class, "getTagKey");
    private static final Method HELPER_GET_AMOUNT =
            resolveMethod(IIngredientHelper.class, "getAmount", Object.class);
    private static volatile long lastCollectedRawCount = -1L;

    private JeiSourceAdapter() {
    }

    public static void resetCollectedCount() {
        lastCollectedRawCount = -1L;
    }

    public static long lastCollectedRawCount() {
        return lastCollectedRawCount;
    }

    public static boolean isDeferredLoading() {
        return JeiPluginBridge.isDeferredLoading();
    }

    /**
     * Counts the recipes currently exposed by JEI across all categories without constructing
     * recipe layouts. Returns {@code -1} if JEI is unavailable or throws.
     */
    public static long countRecipes() {
        IJeiRuntime runtime = JeiPluginBridge.getRuntime();
        if (runtime == null) {
            return -1L;
        }
        try {
            IRecipeManager recipeManager = runtime.getRecipeManager();
            long total = 0L;
            for (IRecipeCategory<?> category : recipeManager.createRecipeCategoryLookup().get().toList()) {
                try {
                    total += recipeManager.createRecipeLookup(category.getRecipeType()).get().count();
                } catch (RuntimeException | LinkageError ignored) {
                    // Match collect()'s per-category error isolation so a broken category cannot
                    // cause perpetual staleness mismatches.
                }
            }
            return total;
        } catch (RuntimeException | LinkageError exception) {
            return -1L;
        }
    }

    /**
     * True when JEI currently exposes a different number of recipes than during the last snapshot.
     */
    public static boolean isIndexStale() {
        long collected = lastCollectedRawCount;
        if (collected < 0L) {
            return false;
        }
        long current = countRecipes();
        return current >= 0L && current != collected;
    }

    /**
     * Starts an incremental client-thread extraction session suitable for time-slicing across
     * frames. Returns {@code null} when JEI is unavailable or cannot enumerate categories.
     */
    static RecipeSnapshotStepper startSession() {
        IJeiRuntime runtime = JeiPluginBridge.getRuntime();
        if (runtime == null) {
            return null;
        }
        try {
            IRecipeManager recipeManager = runtime.getRecipeManager();
            IIngredientManager ingredientManager = runtime.getIngredientManager();
            IFocusFactory focusFactory = runtime.getJeiHelpers().getFocusFactory();
            IFocusGroup emptyFocus = focusFactory.getEmptyFocusGroup();
            List<IRecipeCategory<?>> categories = recipeManager.createRecipeCategoryLookup().get().toList();
            return new CollectionSession(runtime, recipeManager, ingredientManager, focusFactory,
                    emptyFocus, categories);
        } catch (RuntimeException | LinkageError exception) {
            LOGGER.warn("JEI recipe enumeration failed; keeping the previous index", exception);
            return null;
        }
    }

    public static List<NormalizedRecipe> collect() {
        RecipeSnapshotStepper session = startSession();
        if (session == null) {
            return List.of();
        }
        session.step(Long.MAX_VALUE);
        return session.isAborted() ? List.of() : session.results();
    }

    private static final class CollectionSession implements RecipeSnapshotStepper {

        private final IJeiRuntime runtime;
        private final IRecipeManager recipeManager;
        private final IIngredientManager ingredientManager;
        private final IFocusFactory focusFactory;
        private final IFocusGroup emptyFocus;
        private final List<IRecipeCategory<?>> categories;
        private final List<NormalizedRecipe> results = new ArrayList<>();

        private int categoryIndex;
        private CategoryCursor<?> cursor;
        private long rawCount;
        private int skippedCategories;
        private int skippedRecipes;
        private boolean aborted;
        private boolean finished;

        private CollectionSession(IJeiRuntime runtime,
                                  IRecipeManager recipeManager,
                                  IIngredientManager ingredientManager,
                                  IFocusFactory focusFactory,
                                  IFocusGroup emptyFocus,
                                  List<IRecipeCategory<?>> categories) {
            this.runtime = runtime;
            this.recipeManager = recipeManager;
            this.ingredientManager = ingredientManager;
            this.focusFactory = focusFactory;
            this.emptyFocus = emptyFocus;
            this.categories = categories;
        }

        @Override
        public boolean step(long budgetNanos) {
            if (finished) {
                return true;
            }
            if (JeiPluginBridge.getRuntime() != runtime) {
                aborted = true;
                finished = true;
                return true;
            }
            long sliceStart = System.nanoTime();
            boolean progressed = false;
            try {
                while (cursor != null || categoryIndex < categories.size()) {
                    if (cursor == null) {
                        IRecipeCategory<?> category = categories.get(categoryIndex++);
                        cursor = openCategory(category);
                        if (cursor == null) {
                            progressed = true;
                            if (budgetExceeded(sliceStart, budgetNanos)) {
                                return false;
                            }
                            continue;
                        }
                    }
                    while (cursor.hasNext()) {
                        if (progressed && budgetExceeded(sliceStart, budgetNanos)) {
                            return false;
                        }
                        cursor.extractNext(this);
                        progressed = true;
                    }
                    cursor = null;
                    if (progressed && budgetExceeded(sliceStart, budgetNanos)) {
                        return false;
                    }
                }
                lastCollectedRawCount = rawCount;
                finished = true;
                return true;
            } catch (RuntimeException | LinkageError exception) {
                LOGGER.warn("JEI recipe enumeration failed; keeping the previous index", exception);
                aborted = true;
                finished = true;
                return true;
            }
        }

        private <R> CategoryCursor<R> openCategory(IRecipeCategory<R> category) {
            try {
                List<R> recipes = recipeManager.createRecipeLookup(category.getRecipeType()).get().toList();
                rawCount += recipes.size();
                if (recipes.isEmpty()) {
                    return null;
                }
                String categoryId = categoryId(category);
                String machineName = category.getTitle().getString();
                ResourceKey machineIcon = resolveMachineIcon(recipeManager, category, ingredientManager);
                return new CategoryCursor<>(category, categoryId, machineName, machineIcon,
                        CRAFTING_GRID_CATEGORY.equals(categoryId), recipes);
            } catch (RuntimeException | LinkageError exception) {
                skippedCategories++;
                LOGGER.debug("Skipping JEI category {} after extraction failure",
                        categoryId(category), exception);
                return null;
            }
        }

        @Override
        public boolean isAborted() {
            return aborted;
        }

        @Override
        public List<NormalizedRecipe> results() {
            return results;
        }

        @Override
        public int skippedCategories() {
            return skippedCategories;
        }

        @Override
        public int skippedRecipes() {
            return skippedRecipes;
        }

        private static boolean budgetExceeded(long sliceStart, long budgetNanos) {
            return budgetNanos != Long.MAX_VALUE && System.nanoTime() - sliceStart >= budgetNanos;
        }
    }

    private static final class CategoryCursor<R> {

        private final IRecipeCategory<R> category;
        private final String categoryId;
        private final String machineName;
        private final ResourceKey machineIcon;
        private final boolean craftingGrid;
        private final List<R> recipes;
        private int index;

        private CategoryCursor(IRecipeCategory<R> category,
                               String categoryId,
                               String machineName,
                               ResourceKey machineIcon,
                               boolean craftingGrid,
                               List<R> recipes) {
            this.category = category;
            this.categoryId = categoryId;
            this.machineName = machineName;
            this.machineIcon = machineIcon;
            this.craftingGrid = craftingGrid;
            this.recipes = recipes;
        }

        private boolean hasNext() {
            return index < recipes.size();
        }

        private void extractNext(CollectionSession session) {
            R recipe = recipes.get(index++);
            try {
                Optional<IRecipeLayoutDrawable<R>> layout = session.recipeManager
                        .createRecipeLayoutDrawable(category, recipe, session.emptyFocus);
                if (layout.isEmpty()) {
                    return;
                }
                IRecipeSlotsView slotsView = layout.get().getRecipeSlotsView();
                Extraction extraction = extractSlots(slotsView, session.ingredientManager, craftingGrid, -1, null);
                if (extraction.outputs().isEmpty()) {
                    return;
                }
                String baseId = recipeId(category, recipe, categoryId, machineIcon, extraction);
                List<Variant> variants = pairedVariants(session.recipeManager, category, recipe, slotsView,
                        session.ingredientManager, session.focusFactory, craftingGrid);
                if (variants.isEmpty()) {
                    variants = selectableOutputVariants(extraction);
                }
                if (variants.isEmpty()) {
                    variants = List.of(new Variant(baseId, extraction));
                } else {
                    List<Variant> named = new ArrayList<>(variants.size());
                    for (Variant variant : variants) {
                        named.add(new Variant(baseId + "#" + variant.id(), variant.extraction()));
                    }
                    variants = named;
                }
                for (Variant variant : variants) {
                    NormalizedRecipe normalized = normalize(variant.id(), categoryId, machineName, machineIcon,
                            recipe, variant.extraction());
                    if (normalized != null) {
                        session.results.add(normalized);
                    }
                }
            } catch (RuntimeException | LinkageError exception) {
                session.skippedRecipes++;
                LOGGER.debug("Skipping JEI recipe in {} after extraction failure",
                        categoryId, exception);
            }
        }
    }

    private static NormalizedRecipe normalize(String recipeId,
                                              String categoryId,
                                              String machineName,
                                              ResourceKey machineIcon,
                                              Object recipe,
                                              Extraction extraction) {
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
            return null;
        }
        return new NormalizedRecipe(
                recipeId,
                categoryId,
                machineName,
                machineIcon,
                enriched.inputs(),
                enriched.outputs(),
                enriched.processSpec(),
                "jei",
                BASE_PRIORITY_SCORE + enriched.priorityScoreBonus()
        );
    }

    private record Variant(String id, Extraction extraction) {
    }

    /**
     * An output slot with several alternatives (tinting, painting) pairs each with an input candidate.
     * For each alternative JEI lays the recipe out focused on it; the input slots that narrow show its pair.
     * Returns one extraction per alternative, with the alternative's canonical id as the variant id, or none when
     * no output slot has several alternatives or when some alternative narrows no input slot (no pairing is
     * registered with JEI; the caller then keeps the first alternative).
     */
    private static <R> List<Variant> pairedVariants(IRecipeManager recipeManager,
                                                    IRecipeCategory<R> category,
                                                    R recipe,
                                                    IRecipeSlotsView unfocused,
                                                    IIngredientManager ingredientManager,
                                                    IFocusFactory focusFactory,
                                                    boolean craftingGrid) {
        List<IRecipeSlotView> views = unfocused.getSlotViews();
        int outputIndex = -1;
        Map<ResourceKey, ITypedIngredient<?>> alternatives = new LinkedHashMap<>();
        for (int i = 0; i < views.size() && outputIndex < 0; i++) {
            IRecipeSlotView view = views.get(i);
            if (view.isEmpty() || view.getRole() != RecipeIngredientRole.OUTPUT) {
                continue;
            }
            Map<ResourceKey, ITypedIngredient<?>> found = new LinkedHashMap<>();
            for (ITypedIngredient<?> typed : view.getAllIngredients().toList()) {
                convertTypedIngredient(typed, ingredientManager)
                        .ifPresent(conversion -> found.putIfAbsent(conversion.key(), typed));
            }
            if (found.size() > 1) {
                outputIndex = i;
                alternatives = found;
            }
        }
        if (outputIndex < 0) {
            return List.of();
        }
        int[] baseCounts = new int[views.size()];
        for (int i = 0; i < views.size(); i++) {
            RecipeIngredientRole role = views.get(i).getRole();
            if (role == RecipeIngredientRole.INPUT || role == RecipeIngredientRole.CATALYST) {
                baseCounts[i] = candidateCount(views.get(i), ingredientManager);
            }
        }
        List<Variant> variants = new ArrayList<>(alternatives.size());
        for (Map.Entry<ResourceKey, ITypedIngredient<?>> alternative : alternatives.entrySet()) {
            IFocusGroup focus = focusFactory.createFocusGroup(
                    List.of(focusFactory.createFocus(RecipeIngredientRole.OUTPUT, alternative.getValue())));
            Optional<IRecipeLayoutDrawable<R>> layout = recipeManager.createRecipeLayoutDrawable(category, recipe, focus);
            if (layout.isEmpty()) {
                return List.of();
            }
            IRecipeSlotsView focused = layout.get().getRecipeSlotsView();
            List<IRecipeSlotView> focusedViews = focused.getSlotViews();
            if (focusedViews.size() != views.size()) {
                return List.of();
            }
            boolean narrowed = false;
            for (int i = 0; i < views.size() && !narrowed; i++) {
                narrowed = baseCounts[i] > 0
                        && candidateCount(focusedViews.get(i), ingredientManager) < baseCounts[i];
            }
            if (!narrowed) {
                return List.of();
            }
            variants.add(new Variant(alternative.getKey().canonicalId(),
                    extractSlots(focused, ingredientManager, craftingGrid, outputIndex, alternative.getValue())));
        }
        return variants;
    }

    /**
     * Chipped-style workbenches advertise a selectable 1-to-1 conversion as a single tag input slot
     * paired with dozens of individual output slots (all members of that same tag). Treating those
     * outputs as simultaneous makes the chosen input cancel itself out as a byproduct (zero raw
     * materials). Splitting into one single-output conversion per selectable member preserves the
     * true 1-to-1 semantics.
     */
    private static List<Variant> selectableOutputVariants(Extraction extraction) {
        List<OutputSlot> outputs = extraction.outputs();
        if (outputs.size() < 2) {
            return List.of();
        }
        IngredientSlot onlyConsumed = null;
        for (IngredientSlot slot : extraction.inputs()) {
            if (slot.catalyst()) {
                continue;
            }
            if (onlyConsumed != null) {
                return List.of();
            }
            onlyConsumed = slot;
        }
        if (onlyConsumed == null || onlyConsumed.candidates().size() < 2) {
            return List.of();
        }
        Set<ResourceKey> candidateSet = new HashSet<>(onlyConsumed.candidates());
        BigRational consumedAmount = onlyConsumed.effectiveAmountPerCraft(null);
        for (OutputSlot out : outputs) {
            if (!candidateSet.contains(out.resource())
                    || out.expectedAmountPerCraft().compareTo(consumedAmount) > 0) {
                return List.of();
            }
        }
        List<Variant> variants = new ArrayList<>(outputs.size());
        for (OutputSlot out : outputs) {
            variants.add(new Variant(out.resource().canonicalId(),
                    new Extraction(extraction.inputs(), List.of(out))));
        }
        return variants;
    }

    private static int candidateCount(IRecipeSlotView view, IIngredientManager ingredientManager) {
        Set<ResourceKey> keys = new HashSet<>();
        for (ITypedIngredient<?> typed : view.getAllIngredients().toList()) {
            convertTypedIngredient(typed, ingredientManager).ifPresent(conversion -> keys.add(conversion.key()));
        }
        return keys.size();
    }

    private static String categoryId(IRecipeCategory<?> category) {
        ResourceLocation uid = category.getRecipeType().getUid();
        return uid == null ? "jei:unknown" : uid.toString();
    }

    private static <R> ResourceKey resolveMachineIcon(IRecipeManager recipeManager,
                                                       IRecipeCategory<R> category,
                                                       IIngredientManager ingredientManager) {
        String catId = categoryId(category);
        try {
            List<ResourceKey> candidates = new ArrayList<>();
            recipeManager.createRecipeCatalystLookup(category.getRecipeType())
                    .get()
                    .forEach(typed -> convertTypedIngredient(typed, ingredientManager)
                            .ifPresent(conversion -> candidates.add(conversion.key())));
            ResourceKey preferred = com.mekaflow.core.index.RecipeGraphIndex
                    .selectPreferredMachineIcon(catId, candidates);
            if (preferred != null) {
                return preferred;
            }
        } catch (RuntimeException | LinkageError exception) {
            LOGGER.debug("Unable to resolve a JEI catalyst icon for {}", catId, exception);
        }
        return fallbackMachineIcon(catId, category.getTitle().getString());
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
                                           IIngredientManager ingredientManager,
                                           boolean craftingGrid,
                                           int forcedOutputSlot,
                                           ITypedIngredient<?> forcedOutput) {
        Map<InputKey, InputAggregate> inputs = new LinkedHashMap<>();
        Map<ResourceKey, OutputAggregate> outputs = new LinkedHashMap<>();

        List<IRecipeSlotView> slotViews = slotsView.getSlotViews();
        for (int index = 0; index < slotViews.size(); index++) {
            IRecipeSlotView slotView = slotViews.get(index);
            if (slotView.isEmpty()) {
                continue;
            }
            RecipeIngredientRole role = slotView.getRole();
            if (role == RecipeIngredientRole.OUTPUT && index == forcedOutputSlot && forcedOutput != null) {
                convertTypedIngredient(forcedOutput, ingredientManager).ifPresent(conversion ->
                        outputs.computeIfAbsent(conversion.key(), ignored -> new OutputAggregate())
                                .add(conversion.amount()));
            } else if (role == RecipeIngredientRole.OUTPUT) {
                collectOutputs(slotView, ingredientManager, outputs);
            } else if (role == RecipeIngredientRole.INPUT || role == RecipeIngredientRole.CATALYST) {
                collectInput(slotView, ingredientManager, inputs, role == RecipeIngredientRole.CATALYST,
                        craftingGrid);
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
                                     boolean catalyst,
                                     boolean craftingGrid) {
        List<ResourceKey> candidates = new ArrayList<>();
        Map<ResourceKey, IngredientSlot.Remainder> remainders = new LinkedHashMap<>();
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
                if (craftingGrid && !catalyst && typed.getIngredient() instanceof ItemStack stack) {
                    craftingRemainder(stack).ifPresent(left -> remainders.put(mapped.key(), left));
                }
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
        inputs.computeIfAbsent(key, ignored -> new InputAggregate()).add(amount, remainders);
    }

    /** JEI does not carry remainders, so the crafting grid's is read from the item itself. */
    private static Optional<IngredientSlot.Remainder> craftingRemainder(ItemStack stack) {
        if (stack.isEmpty() || !stack.hasCraftingRemainingItem()) {
            return Optional.empty();
        }
        ItemStack left = stack.getCraftingRemainingItem();
        if (left.isEmpty()) {
            return Optional.empty();
        }
        return IngredientKeyMapper.fromItemStack(left).map(conversion -> new IngredientSlot.Remainder(
                conversion.key(), BigRational.of(Math.max(1, left.getCount()))));
    }

    private static void collectOutputs(IRecipeSlotView slotView,
                                       IIngredientManager ingredientManager,
                                       Map<ResourceKey, OutputAggregate> outputs) {
        // Ingredients inside a single JEI output slot are cycling alternatives, not simultaneous outputs.
        // Take the first valid one, not the one displayed at this moment: the display cycles with time,
        // so it would make each extraction differ.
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
                    BigRational.ONE,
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

        private OutputSlot toSlot(ResourceKey key) {
            return OutputSlot.of(key, amount);
        }
    }
}
