package com.mekaflow.neoforge.provider;

import appeng.api.config.PowerUnit;
import appeng.recipes.handlers.ChargerRecipe;
import appeng.recipes.handlers.InscriberProcessType;
import appeng.recipes.handlers.InscriberRecipe;
import appeng.recipes.transform.TransformRecipe;
import com.mekaflow.core.math.BigRational;
import com.mekaflow.core.model.AccuracyLevel;
import com.mekaflow.core.model.IngredientSlot;
import com.mekaflow.core.model.MachineTier;
import com.mekaflow.core.model.ProcessSpec;
import com.mekaflow.core.model.UpgradeFormulas;
import com.mekaflow.core.model.UpgradeType;
import com.mekaflow.neoforge.ModIntegrations;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Stage B calculator for Applied Energistics 2 19.x (1.21.1 NeoForge).
 *
 * <p>The AE-to-FE ratio is read from {@link PowerUnit} on every enrichment so config overrides
 * are honoured. Inscriber and Molecular Assembler timings/energy follow the AE2 block entity
 * primary sources and are implemented by the shared core formulas.</p>
 *
 * <p>This class references AE2 types directly and must only be class-loaded after
 * {@link ModIntegrations#AE2} has been confirmed present. {@link ProcessProviderRegistry}
 * enforces that boundary by instantiating the class reflectively.</p>
 */
public final class Ae2ProcessProvider implements ModProcessProvider {

    public static final String PROVIDER_ID = "ae2";
    public static final int PRIORITY = 200;

    public static final String INSCRIBER_CATEGORY = "ae2:inscriber";
    public static final String CHARGER_CATEGORY = "ae2:charger";
    public static final String TRANSFORM_CATEGORY = "ae2:transform";
    public static final String TRANSFORM_JEI_CATEGORY = "ae2:item_transformation";
    public static final String MOLECULAR_ASSEMBLER_CATEGORY = "ae2:molecular_assembler";

    private static final String INSCRIBER_FORMULA_ID = "ae2:inscriber";
    private static final String CHARGER_FORMULA_ID = "ae2:charger";
    private static final String TRANSFORM_FORMULA_ID = "ae2:transform";
    private static final String MOLECULAR_ASSEMBLER_FORMULA_ID = "ae2:molecular_assembler";

    private static final BigRational INSCRIBER_BASE_TICKS = BigRational.of(116L);
    private static final BigRational CHARGER_BASE_TICKS = BigRational.of(50L);
    private static final BigRational TRANSFORM_BASE_TICKS = BigRational.of(20L);
    private static final BigRational MOLECULAR_ASSEMBLER_BASE_TICKS = BigRational.of(10L);
    private static final BigRational CHARGER_TOTAL_AE = BigRational.of(1600L);

    public static final MachineTier MOLECULAR_ASSEMBLER_TIER = new MachineTier(
            MOLECULAR_ASSEMBLER_CATEGORY,
            "Molecular Assembler",
            1,
            BigRational.ONE,
            BigRational.ONE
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
        if (context == null) {
            return false;
        }
        String categoryId = normalize(context.categoryId());
        if (INSCRIBER_CATEGORY.equals(categoryId)
                || CHARGER_CATEGORY.equals(categoryId)
                || TRANSFORM_CATEGORY.equals(categoryId)
                || TRANSFORM_JEI_CATEGORY.equals(categoryId)
                || MOLECULAR_ASSEMBLER_CATEGORY.equals(categoryId)) {
            return true;
        }
        Object rawRecipe = context.rawRecipe();
        return rawRecipe instanceof InscriberRecipe
                || rawRecipe instanceof ChargerRecipe
                || rawRecipe instanceof TransformRecipe;
    }

    @Override
    public EnrichedRecipe enrich(RecipeContext context) {
        if (context == null) {
            return new EnrichedRecipe(ProcessSpec.unknown(), List.of(), List.of(), 0);
        }
        String categoryId = normalize(context.categoryId());
        double aeToFe = aeToFeRatio();

        if (INSCRIBER_CATEGORY.equals(categoryId) || context.rawRecipe() instanceof InscriberRecipe) {
            return enrichInscriber(context, aeToFe);
        }
        if (CHARGER_CATEGORY.equals(categoryId) || context.rawRecipe() instanceof ChargerRecipe) {
            return EnrichedRecipe.of(chargerSpec(aeToFe), context);
        }
        if (TRANSFORM_CATEGORY.equals(categoryId)
                || TRANSFORM_JEI_CATEGORY.equals(categoryId)
                || context.rawRecipe() instanceof TransformRecipe) {
            return EnrichedRecipe.of(transformSpec(), context);
        }
        if (MOLECULAR_ASSEMBLER_CATEGORY.equals(categoryId)) {
            return EnrichedRecipe.of(molecularAssemblerSpec(aeToFe), context);
        }
        return EnrichedRecipe.unknown(context);
    }

    /**
     * Live AE-to-FE conversion ratio (AE2 default is 2.0 FE per AE).
     */
    public static double aeToFeRatio() {
        double ratio = PowerUnit.AE.convertTo(PowerUnit.FE, 1.0d);
        return Double.isFinite(ratio) && ratio > 0.0d ? ratio : 1.0d;
    }

    /**
     * Inscriber spec: 116 base ticks and 20 AE/t active draw at zero acceleration cards.
     */
    public static ProcessSpec inscriberSpec(double aeToFeRatio) {
        double ratio = sanitizeRatio(aeToFeRatio);
        return new ProcessSpec(
                INSCRIBER_BASE_TICKS,
                BigRational.of(20L).multiply(BigRational.ofDouble(ratio)),
                MachineTier.NORMAL,
                List.of(MachineTier.NORMAL),
                List.of(UpgradeType.AE2_ACCELERATION),
                INSCRIBER_FORMULA_ID,
                UpgradeFormulas.ae2Inscriber(ratio),
                AccuracyLevel.EXACT
        );
    }

    /**
     * Charger spec: one operation consumes the 1600 AE internal buffer over roughly 50 ticks.
     */
    public static ProcessSpec chargerSpec(double aeToFeRatio) {
        double ratio = sanitizeRatio(aeToFeRatio);
        BigRational fePerTick = CHARGER_TOTAL_AE
                .divide(CHARGER_BASE_TICKS)
                .multiply(BigRational.ofDouble(ratio));
        return new ProcessSpec(
                CHARGER_BASE_TICKS,
                fePerTick,
                MachineTier.NORMAL,
                List.of(MachineTier.NORMAL),
                List.of(),
                CHARGER_FORMULA_ID,
                UpgradeFormulas.passthrough(),
                AccuracyLevel.CONFIG_DERIVED
        );
    }

    /**
     * World transform recipes are effectively instant and draw no AE.
     */
    public static ProcessSpec transformSpec() {
        return new ProcessSpec(
                TRANSFORM_BASE_TICKS,
                BigRational.ZERO,
                MachineTier.NORMAL,
                List.of(MachineTier.NORMAL),
                List.of(),
                TRANSFORM_FORMULA_ID,
                UpgradeFormulas.passthrough(),
                AccuracyLevel.ESTIMATED
        );
    }

    /**
     * Molecular Assembler spec used when a crafting recipe is explicitly switched to an assembler
     * (0-5 acceleration cards: 10/8/6/5/4/2 ticks).
     */
    public static ProcessSpec molecularAssemblerSpec(double aeToFeRatio) {
        double ratio = sanitizeRatio(aeToFeRatio);
        return new ProcessSpec(
                MOLECULAR_ASSEMBLER_BASE_TICKS,
                BigRational.of(10L).multiply(BigRational.ofDouble(ratio)),
                MOLECULAR_ASSEMBLER_TIER,
                List.of(MOLECULAR_ASSEMBLER_TIER),
                List.of(UpgradeType.AE2_ACCELERATION_5),
                MOLECULAR_ASSEMBLER_FORMULA_ID,
                UpgradeFormulas.ae2MolecularAssembler(ratio),
                AccuracyLevel.CONFIG_DERIVED
        );
    }

    /**
     * Optional enrichment for a vanilla crafting recipe that the user switched to an AE2
     * Molecular Assembler. Plain {@code minecraft:crafting} stays with the vanilla provider.
     */
    public static EnrichedRecipe enrichCraftingAsMolecularAssembler(RecipeContext context,
                                                                    double aeToFeRatio) {
        if (context == null) {
            return new EnrichedRecipe(ProcessSpec.unknown(), List.of(), List.of(), 0);
        }
        return new EnrichedRecipe(
                molecularAssemblerSpec(aeToFeRatio),
                context.inputs(),
                context.outputs(),
                0
        );
    }

    private static EnrichedRecipe enrichInscriber(RecipeContext context, double aeToFe) {
        InscriberRecipe recipe = context.rawRecipe() instanceof InscriberRecipe inscriber
                ? inscriber
                : null;
        List<IngredientSlot> inputs = refineInscriberInputs(context.inputs(), recipe);
        return new EnrichedRecipe(inscriberSpec(aeToFe), inputs, context.outputs(), 0);
    }

    /**
     * INSCRIBE recipes use the top/bottom press plates as non-consumed catalysts. PRESS recipes
     * consume every input, including the press plate.
     */
    private static List<IngredientSlot> refineInscriberInputs(List<IngredientSlot> inputs,
                                                              InscriberRecipe recipe) {
        if (recipe == null) {
            return inputs;
        }
        InscriberProcessType processType = recipe.getProcessType();
        if (processType == InscriberProcessType.PRESS) {
            List<IngredientSlot> consumed = new ArrayList<>(inputs.size());
            for (IngredientSlot slot : inputs) {
                consumed.add(copyWithCatalyst(slot, false));
            }
            return List.copyOf(consumed);
        }
        if (processType != InscriberProcessType.INSCRIBE) {
            return inputs;
        }

        Set<String> pressItemIds = new HashSet<>();
        pressItemIds.addAll(itemIds(recipe.getTopOptional()));
        pressItemIds.addAll(itemIds(recipe.getBottomOptional()));
        if (pressItemIds.isEmpty()) {
            return inputs;
        }

        List<IngredientSlot> refined = new ArrayList<>(inputs.size());
        for (IngredientSlot slot : inputs) {
            boolean isPressPlate = slot.candidates().stream()
                    .anyMatch(key -> pressItemIds.contains(key.id()));
            refined.add(isPressPlate ? copyWithCatalyst(slot, true) : slot);
        }
        return List.copyOf(refined);
    }

    private static IngredientSlot copyWithCatalyst(IngredientSlot slot, boolean catalyst) {
        if (slot.catalyst() == catalyst) {
            return slot;
        }
        return new IngredientSlot(
                slot.candidates(),
                slot.tagId(),
                slot.amount(),
                slot.chance(),
                catalyst,
                slot.affectedBySecondaryUpgrade(),
                slot.remainders()
        );
    }

    private static Set<String> itemIds(Ingredient ingredient) {
        if (ingredient == null) {
            return Set.of();
        }
        Set<String> ids = new HashSet<>();
        for (ItemStack stack : ingredient.getItems()) {
            if (stack == null || stack.isEmpty()) {
                continue;
            }
            ResourceLocation id = BuiltInRegistries.ITEM.getKey(stack.getItem());
            if (id != null) {
                ids.add(id.toString());
            }
        }
        return ids;
    }

    private static String normalize(String categoryId) {
        return categoryId == null ? "" : categoryId.trim();
    }

    private static double sanitizeRatio(double ratio) {
        return Double.isFinite(ratio) && ratio > 0.0d ? ratio : 1.0d;
    }
}
