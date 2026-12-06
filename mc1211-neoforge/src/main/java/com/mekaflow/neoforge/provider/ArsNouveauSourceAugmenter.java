package com.mekaflow.neoforge.provider;

import com.mekaflow.core.math.BigRational;
import com.mekaflow.core.model.IngredientSlot;
import com.mekaflow.core.model.ResourceKey;
import com.mekaflow.core.model.ResourceKind;
import com.mekaflow.neoforge.ModIntegrations;
import com.mojang.logging.LogUtils;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import org.slf4j.Logger;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * Adds the Source an Ars Nouveau recipe drains, and marks Imbuement Chamber pedestal items as
 * non-consumed catalysts.
 *
 * <p>Ars Nouveau's JEI categories only draw the Source cost as text, so Stage A never sees it.
 * Its Imbuement category also lists pedestal items as inputs although the chamber only reads
 * them. Ars Nouveau types are resolved reflectively in the constructor; the registry only
 * instantiates this class after {@link ModIntegrations#ARS_NOUVEAU} is confirmed present, and a
 * failed lookup leaves the augmenter unregistered.</p>
 */
public final class ArsNouveauSourceAugmenter implements RecipeInputAugmenter {

    public static final String AUGMENTER_ID = "ars_nouveau_source";
    public static final String SOURCE_ID = "ars_nouveau:source";
    public static final String SOURCE_NAME_KEY = "resource.mekaflow.ars_nouveau.source";

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final String RECIPES_PACKAGE = "com.hollingsworth.arsnouveau.common.crafting.recipes.";

    private final Class<?> enchantingRecipe;
    private final Method sourceCost;
    private final Method consumesSource;
    private final Class<?> imbuementRecipe;
    private final Method imbuementSource;
    private final Method imbuementInput;

    public ArsNouveauSourceAugmenter() throws ReflectiveOperationException {
        enchantingRecipe = Class.forName(RECIPES_PACKAGE + "IEnchantingRecipe");
        sourceCost = enchantingRecipe.getMethod("sourceCost");
        consumesSource = enchantingRecipe.getMethod("consumesSource");
        imbuementRecipe = Class.forName(RECIPES_PACKAGE + "ImbuementRecipe");
        imbuementSource = imbuementRecipe.getMethod("getSource");
        imbuementInput = imbuementRecipe.getMethod("getInput");
    }

    @Override
    public String augmenterId() {
        return AUGMENTER_ID;
    }

    @Override
    public boolean supports(RecipeContext context) {
        Object raw = context.rawRecipe();
        return enchantingRecipe.isInstance(raw) || imbuementRecipe.isInstance(raw);
    }

    @Override
    public EnrichedRecipe augment(RecipeContext context, EnrichedRecipe enriched) {
        Object raw = context.rawRecipe();
        List<IngredientSlot> inputs = enriched.inputs();
        long source;
        try {
            if (imbuementRecipe.isInstance(raw)) {
                Object srcVal = imbuementSource.invoke(raw);
                source = srcVal instanceof Number number ? number.longValue() : 0L;
                Object inputVal = imbuementInput.invoke(raw);
                if (inputVal instanceof Ingredient reagent) {
                    inputs = markPedestalsAsCatalysts(inputs, reagent, context.recipeId());
                }
            } else {
                Object consumes = consumesSource.invoke(raw);
                if (Boolean.TRUE.equals(consumes)) {
                    Object costVal = sourceCost.invoke(raw);
                    source = costVal instanceof Number number ? number.longValue() : 0L;
                } else {
                    source = 0L;
                }
            }
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException("Unable to read Ars Nouveau recipe " + context.recipeId(), exception);
        }

        if (source > 0 && inputs.stream().noneMatch(ArsNouveauSourceAugmenter::isSourceSlot)) {
            List<IngredientSlot> withSource = new ArrayList<>(inputs);
            withSource.add(IngredientSlot.of(sourceKey(), source));
            inputs = withSource;
        }
        return new EnrichedRecipe(enriched.processSpec(), inputs, enriched.outputs(), enriched.priorityScoreBonus());
    }

    /**
     * The chamber consumes one reagent and only reads its pedestals. The first item slot that
     * matches the reagent stays consumed at one item; every other item slot becomes a catalyst.
     */
    private static List<IngredientSlot> markPedestalsAsCatalysts(List<IngredientSlot> inputs,
                                                                 Ingredient reagent,
                                                                 String recipeId) {
        int reagentIndex = -1;
        for (int i = 0; i < inputs.size(); i++) {
            if (inputs.get(i).candidates().stream().anyMatch(key -> matchesItem(reagent, key))) {
                reagentIndex = i;
                break;
            }
        }
        if (reagentIndex < 0) {
            LOGGER.debug("No input slot of Imbuement recipe {} matches its reagent; pedestals left as inputs",
                    recipeId);
            return inputs;
        }
        List<IngredientSlot> refined = new ArrayList<>(inputs.size() + 1);
        for (int i = 0; i < inputs.size(); i++) {
            IngredientSlot slot = inputs.get(i);
            if (i == reagentIndex) {
                refined.add(new IngredientSlot(slot.candidates(), slot.tagId(), BigRational.ONE,
                        slot.chance(), false, slot.affectedBySecondaryUpgrade(), slot.remainders()));
                BigRational extraPedestals = slot.amount().subtract(BigRational.ONE);
                if (extraPedestals.isPositive()) {
                    // Stage A merges identical reagent + pedestal items into one slot; preserve the pedestal as catalyst
                    refined.add(new IngredientSlot(slot.candidates(), slot.tagId(), extraPedestals,
                            slot.chance(), true, slot.affectedBySecondaryUpgrade(), slot.remainders()));
                }
            } else if (slot.primaryCandidate().kind() == ResourceKind.ITEM && !slot.catalyst()) {
                refined.add(new IngredientSlot(slot.candidates(), slot.tagId(), slot.amount(),
                        slot.chance(), true, slot.affectedBySecondaryUpgrade(), slot.remainders()));
            } else {
                refined.add(slot);
            }
        }
        return refined;
    }

    private static boolean matchesItem(Ingredient ingredient, ResourceKey key) {
        if (key.kind() != ResourceKind.ITEM) {
            return false;
        }
        ResourceLocation id = ResourceLocation.tryParse(key.id());
        return id != null && BuiltInRegistries.ITEM.getOptional(id)
                .map(item -> ingredient.test(new ItemStack(item)))
                .orElse(false);
    }

    private static boolean isSourceSlot(IngredientSlot slot) {
        return slot.candidates().stream()
                .anyMatch(key -> key.kind() == ResourceKind.CUSTOM && SOURCE_ID.equals(key.id()));
    }

    private static ResourceKey sourceKey() {
        return new ResourceKey(ResourceKind.CUSTOM, SOURCE_ID, "",
                Component.translatable(SOURCE_NAME_KEY).getString());
    }
}
