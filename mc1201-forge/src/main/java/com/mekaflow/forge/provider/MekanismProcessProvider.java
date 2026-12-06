package com.mekaflow.forge.provider;

import com.mekaflow.core.math.BigRational;
import com.mekaflow.core.model.AccuracyLevel;
import com.mekaflow.core.model.IngredientSlot;
import com.mekaflow.core.model.MachineTier;
import com.mekaflow.core.model.OperationTiming;
import com.mekaflow.core.model.OutputSlot;
import com.mekaflow.core.model.ProcessSpec;
import com.mekaflow.core.model.ResourceKey;
import com.mekaflow.core.model.ResourceKind;
import com.mekaflow.core.model.UpgradeFormula;
import com.mekaflow.core.model.UpgradeFormulas;
import com.mekaflow.core.model.UpgradeType;
import com.mekaflow.forge.ModIntegrations;
import com.mekaflow.forge.extract.IngredientKeyMapper;
import mekanism.api.math.FloatingLong;
import mekanism.api.recipes.ElectrolysisRecipe;
import mekanism.api.recipes.NucleosynthesizingRecipe;
import mekanism.api.recipes.PressurizedReactionRecipe;
import mekanism.api.recipes.SawmillRecipe;
import mekanism.common.config.MekanismConfig;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Stage B calculator for Mekanism 10.4 (1.20.1 Forge).
 *
 * <p>All values are resolved from the live Mekanism config on every enrichment, so config edits
 * and server-to-client sync are reflected without restarting. Energy config values are expressed
 * in Joules/tick and converted to FE/tick through
 * {@code MekanismConfig.general.forgeConversionRate}.</p>
 *
 * <p>This class references Mekanism types directly and must only be class-loaded after
 * {@link ModIntegrations#MEKANISM} has been confirmed present. {@link ProcessProviderRegistry}
 * enforces that boundary by instantiating the class reflectively.</p>
 */
public final class MekanismProcessProvider implements ModProcessProvider {

    public static final String PROVIDER_ID = "mekanism";
    public static final int PRIORITY = 200;

    private static final int MAX_UPGRADES = 8;
    private static final String FORMULA_ID = "mekanism:exponential";
    private static final double EMPOWERED_DEFAULT_MULTIPLIER = 20.0d;

    private static final Map<String, CategoryRule> RULES = createRules();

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
        return context != null && RULES.containsKey(normalize(context.categoryId()));
    }

    @Override
    public EnrichedRecipe enrich(RecipeContext context) {
        if (context == null) {
            return new EnrichedRecipe(ProcessSpec.unknown(), List.of(), List.of(), 0);
        }
        CategoryRule rule = RULES.get(normalize(context.categoryId()));
        if (rule == null) {
            return EnrichedRecipe.unknown(context);
        }

        if (rule.instantFree()) {
            ProcessSpec instantSpec = ProcessSpec.instant();
            return new EnrichedRecipe(instantSpec, context.inputs(), context.outputs(), 0);
        }

        BigRational baseTicks = rule.baseTicks().apply(context.rawRecipe());
        if (baseTicks == null || baseTicks.isNegative()) {
            baseTicks = BigRational.ZERO;
        }

        FloatingLong joulesPerTick = rule.joulesPerTick().apply(context.rawRecipe());
        BigRational baseFePerTick = joulesToFe(joulesPerTick);

        // The stack upgrade is Mekanism: Extras'. Only the add-on factories (Extras' TileEntityExtraFactory and
        // Evolved Mekanism Extras' TileEntityEMExtraFactory) take it, as 2^stack operations a slot; Mekanism's own
        // factories, Evolved Mekanism's tiers included, do not (jars 1.5.0 / 1.5.0-fix1 / 1.2.1-fix4)
        List<MachineTier> tiers = availableTiers(rule.factory());
        boolean stackSupported = tiers.stream().anyMatch(MekanismProcessProvider::takesStack);
        boolean empoweredLoaded = ModIntegrations.isLoaded(ModIntegrations.MEKANISM_EMPOWERED);
        List<UpgradeType> upgrades = rule.upgradeable()
                ? supportedUpgrades(rule.gasUpgrade(), stackSupported, empoweredLoaded)
                : List.of();

        ProcessSpec spec = new ProcessSpec(
                baseTicks,
                baseFePerTick,
                MachineTier.NORMAL,
                tiers,
                upgrades,
                FORMULA_ID,
                stackOnlyOnStackTiers(UpgradeFormulas.exponentialMekanism(
                        maxUpgradeMultiplier(),
                        MAX_UPGRADES,
                        MAX_UPGRADES,
                        MAX_UPGRADES,
                        rule.gasUpgrade(),
                        stackSupported,
                        false,
                        rule.timing(),
                        empoweredLoaded ? empoweredMultiplier() : 0.0d
                )),
                AccuracyLevel.CONFIG_DERIVED
        );

        List<IngredientSlot> inputs = rule.stripHelperCatalysts()
                ? stripHelperCatalysts(context.inputs())
                : context.inputs();
        if (rule.gasUpgrade()) {
            inputs = markSecondaryChemicalInputs(inputs);
        }
        return new EnrichedRecipe(spec, inputs, secondaryChanceApplied(context.rawRecipe(), context.outputs()), 0);
    }

    /**
     * JEI lists the sawmill's secondary output without its chance, so it would count as always made.
     * Restores the recipe's chance on an output only the secondary definition makes and that arrived as certain;
     * EMI already carries the chance and is left as it is.
     */
    private static List<OutputSlot> secondaryChanceApplied(Object rawRecipe, List<OutputSlot> outputs) {
        if (!(rawRecipe instanceof SawmillRecipe sawmill)) {
            return outputs;
        }
        double chance = sawmill.getSecondaryChance();
        if (!(chance > 0.0d && chance < 1.0d)) {
            return outputs;
        }
        Set<ResourceKey> main = itemKeys(sawmill.getMainOutputDefinition());
        Set<ResourceKey> secondary = itemKeys(sawmill.getSecondaryOutputDefinition());
        BigRational secondaryChance = BigRational.ofDouble(chance);
        List<OutputSlot> adjusted = new ArrayList<>(outputs.size());
        for (OutputSlot slot : outputs) {
            boolean onlySecondary = secondary.contains(slot.resource()) && !main.contains(slot.resource());
            adjusted.add(onlySecondary && slot.chance().equals(BigRational.ONE)
                    ? OutputSlot.withChance(slot.resource(), slot.amount(), secondaryChance)
                    : slot);
        }
        return List.copyOf(adjusted);
    }

    private static Set<ResourceKey> itemKeys(List<ItemStack> stacks) {
        Set<ResourceKey> keys = new HashSet<>();
        for (ItemStack stack : stacks) {
            IngredientKeyMapper.fromItemStack(stack).ifPresent(conversion -> keys.add(conversion.key()));
        }
        return keys;
    }

    /**
     * Converts a Joules/tick config value to FE/tick using the live Forge conversion rate.
     */
    public static BigRational joulesToFe(FloatingLong joules) {
        if (joules == null) {
            return BigRational.ZERO;
        }
        double rate = MekanismConfig.general.forgeConversionRate.get().doubleValue();
        if (!Double.isFinite(rate) || rate <= 0.0d) {
            // Invalid config values must not crash recipe extraction.
            rate = 1.0d;
        }
        double fe = joules.doubleValue() / rate;
        if (!Double.isFinite(fe) || fe < 0.0d) {
            return BigRational.ZERO;
        }
        return BigRational.ofDouble(fe);
    }

    /**
     * Live {@code maxUpgradeMultiplier}; guarded so an invalid config cannot divide by zero.
     */
    public static double maxUpgradeMultiplier() {
        double multiplier = MekanismConfig.general.maxUpgradeMultiplier.get();
        return Double.isFinite(multiplier) && multiplier >= 1.0d ? multiplier : 1.0d;
    }

    /**
     * The machine and the factories that run Mekanism's factory recipes: Mekanism's own, then each installed
     * add-on's. Astral Mekanism's tiers belong to its own factories, not these.
     */
    private static List<MachineTier> availableTiers(boolean factory) {
        if (!factory) {
            return List.of(MachineTier.NORMAL);
        }
        List<MachineTier> tiers = new ArrayList<>(MachineTier.MEKANISM_FACTORY_TIERS);
        if (ModIntegrations.isLoaded(ModIntegrations.EVOLVED_MEKANISM)) {
            tiers.addAll(MachineTier.EVOLVED_FACTORY_TIERS);
        }
        if (ModIntegrations.isLoaded(ModIntegrations.MEKANISM_EXTRAS)) {
            tiers.addAll(MachineTier.EXTRAS_FACTORY_TIERS);
        }
        if (ModIntegrations.isLoaded(ModIntegrations.EVOLVED_MEKANISM_EXTRAS)) {
            tiers.addAll(MachineTier.EMEXTRAS_FACTORY_TIERS);
        }
        return List.copyOf(tiers);
    }

    private static boolean takesStack(MachineTier tier) {
        return MachineTier.EXTRAS_FACTORY_TIERS.contains(tier) || MachineTier.EMEXTRAS_FACTORY_TIERS.contains(tier);
    }

    /** Drops the stack upgrade on a tier whose factory has no slot for it, keeping the formula's name. */
    private static UpgradeFormula stackOnlyOnStackTiers(UpgradeFormula formula) {
        return UpgradeFormula.named(formula.id(), (spec, upgrades, tier) -> {
            if (takesStack(tier) || !upgrades.containsKey(UpgradeType.AME_STACK.id())) {
                return formula.evaluate(spec, upgrades, tier);
            }
            Map<String, Integer> withoutStack = new HashMap<>(upgrades);
            withoutStack.remove(UpgradeType.AME_STACK.id());
            return formula.evaluate(spec, withoutStack, tier);
        });
    }

    private static volatile boolean empoweredLookupDone;
    private static volatile Object empoweredConfigInstance;
    private static volatile java.lang.reflect.Method empoweredMultiplierMethod;

    /**
     * Mekanism: Empowered's own {@code maxUpgradeMultiplier} (20 by default). It is a Kotlin object, read
     * reflectively so this class does not link against it; the reflection lookup is cached once.
     */
    static double empoweredMultiplier() {
        if (!empoweredLookupDone) {
            try {
                Class<?> config = Class.forName("dev.lapis256.mekanism_empowered.common.config.MekEmpGeneralConfig");
                empoweredConfigInstance = config.getField("INSTANCE").get(null);
                empoweredMultiplierMethod = config.getMethod("getMaxUpgradeMultiplier");
            } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
                empoweredConfigInstance = null;
                empoweredMultiplierMethod = null;
            }
            empoweredLookupDone = true;
        }
        java.lang.reflect.Method method = empoweredMultiplierMethod;
        if (method == null) {
            return EMPOWERED_DEFAULT_MULTIPLIER;
        }
        try {
            Object raw = method.invoke(empoweredConfigInstance);
            double multiplier = raw instanceof Number number ? number.doubleValue() : Double.NaN;
            return Double.isFinite(multiplier) && multiplier >= 1.0d ? multiplier : EMPOWERED_DEFAULT_MULTIPLIER;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError exception) {
            return EMPOWERED_DEFAULT_MULTIPLIER;
        }
    }

    private static List<UpgradeType> supportedUpgrades(boolean gasUpgrade, boolean stackSupported,
                                                       boolean empoweredLoaded) {
        List<UpgradeType> upgrades = new ArrayList<>(6);
        upgrades.add(UpgradeType.MEKANISM_SPEED);
        upgrades.add(UpgradeType.MEKANISM_ENERGY);
        if (gasUpgrade) {
            upgrades.add(UpgradeType.MEKANISM_GAS);
        }
        if (stackSupported) {
            upgrades.add(UpgradeType.AME_STACK);
        }
        if (empoweredLoaded) {
            // Empowered gives both to every machine that takes speed and energy upgrades
            upgrades.add(UpgradeType.EMPOWERED_SPEED);
            upgrades.add(UpgradeType.EMPOWERED_ENERGY);
        }
        return List.copyOf(upgrades);
    }

    /**
     * Marks the secondary Gas input so the core formula scales it by M^(speed/8 - gas/8).
     * Other chemicals (infusion, pigment, slurry) are deliberately left untouched.
     */
    private static List<IngredientSlot> markSecondaryChemicalInputs(List<IngredientSlot> inputs) {
        List<IngredientSlot> adjusted = new ArrayList<>(inputs.size());
        for (IngredientSlot slot : inputs) {
            boolean isGasInput = !slot.catalyst()
                    && slot.candidates().stream().anyMatch(key -> key.kind() == ResourceKind.GAS);
            if (!isGasInput || slot.affectedBySecondaryUpgrade()) {
                adjusted.add(slot);
                continue;
            }
            adjusted.add(new IngredientSlot(
                    slot.candidates(),
                    slot.tagId(),
                    slot.amount(),
                    slot.chance(),
                    false,
                    true,
                    slot.remainders()
            ));
        }
        return List.copyOf(adjusted);
    }

    private static List<IngredientSlot> stripHelperCatalysts(List<IngredientSlot> inputs) {
        boolean hasChemicalInput = inputs.stream()
                .anyMatch(slot -> !slot.catalyst()
                        && slot.candidates().stream().anyMatch(key -> isChemicalKind(key.kind())));
        if (!hasChemicalInput) {
            return inputs;
        }
        List<IngredientSlot> filtered = new ArrayList<>(inputs.size());
        for (IngredientSlot slot : inputs) {
            if (!slot.catalyst()) {
                filtered.add(slot);
            }
        }
        return filtered.isEmpty() ? inputs : List.copyOf(filtered);
    }

    private static boolean isChemicalKind(ResourceKind kind) {
        return kind == ResourceKind.CHEMICAL
                || kind == ResourceKind.GAS
                || kind == ResourceKind.INFUSE_TYPE
                || kind == ResourceKind.PIGMENT
                || kind == ResourceKind.SLURRY;
    }

    private static String normalize(String categoryId) {
        return categoryId == null ? "" : categoryId.trim();
    }

    private static Map<String, CategoryRule> createRules() {
        Map<String, CategoryRule> rules = new HashMap<>();

        register(rules, fixed(() -> MekanismConfig.usage.enrichmentChamber.get(), 200L, false, true),
                "mekanism:enriching", "mekanism:enrichment_chamber");
        register(rules, fixed(() -> MekanismConfig.usage.crusher.get(), 200L, false, true),
                "mekanism:crushing", "mekanism:crusher");
        register(rules, fixed(() -> MekanismConfig.usage.energizedSmelter.get(), 200L, false, true),
                "mekanism:smelting", "mekanism:energized_smelter");
        register(rules, fixed(() -> MekanismConfig.usage.combiner.get(), 200L, false, true),
                "mekanism:combining", "mekanism:combiner");
        register(rules, fixed(() -> MekanismConfig.usage.metallurgicInfuser.get(), 200L, false, true, true),
                "mekanism:metallurgic_infusing", "mekanism:metallurgic_infuser");
        register(rules, fixed(() -> MekanismConfig.usage.precisionSawmill.get(), 200L, false, true),
                "mekanism:sawing", "mekanism:precision_sawmill");
        register(rules, fixed(() -> MekanismConfig.usage.osmiumCompressor.get(), 200L, true, true, true),
                "mekanism:compressing", "mekanism:osmium_compressor");
        register(rules, fixed(() -> MekanismConfig.usage.purificationChamber.get(), 200L, true, true, true),
                "mekanism:purifying", "mekanism:purification_chamber");
        register(rules, fixed(() -> MekanismConfig.usage.chemicalInjectionChamber.get(), 200L, true, true, true),
                "mekanism:injecting", "mekanism:chemical_injection_chamber");
        register(rules, fixed(() -> MekanismConfig.usage.chemicalDissolutionChamber.get(), 100L, true, false, true),
                "mekanism:chemical_dissolution_chamber", "mekanism:dissolution");
        register(rules, fixed(() -> MekanismConfig.usage.chemicalCrystallizer.get(), 200L, false, false),
                "mekanism:chemical_crystallizer", "mekanism:crystallizing");
        register(rules, fixed(() -> MekanismConfig.usage.oxidationChamber.get(), 100L, false, false),
                "mekanism:chemical_oxidizer", "mekanism:oxidizing");
        register(rules, fixed(() -> MekanismConfig.usage.chemicalInfuser.get(), 1L, false, false).everyTick(),
                "mekanism:chemical_infuser", "mekanism:chemical_infusing");
        register(rules, fixed(() -> MekanismConfig.usage.chemicalWasher.get(), 1L, false, false).everyTick(),
                "mekanism:chemical_washer", "mekanism:washing");
        register(rules, fixed(() -> MekanismConfig.usage.isotopicCentrifuge.get(), 1L, false, false).everyTick(),
                "mekanism:isotopic_centrifuge", "mekanism:centrifuging");
        register(rules, fixed(() -> MekanismConfig.usage.rotaryCondensentrator.get(), 1L, false, false).everyTick(),
                "mekanism:condensentrating", "mekanism:decondensentrating",
                "mekanism:rotary_condensentrator");
        register(rules, new CategoryRule(
                        MekanismProcessProvider::electrolysisJoules,
                        raw -> BigRational.ONE,
                        false,
                        false,
                        false,
                        false).everyTick(),
                "mekanism:electrolytic_separator", "mekanism:separating");
        register(rules, new CategoryRule(
                        raw -> MekanismConfig.usage.pressurizedReactionBase.get()
                                .add(raw instanceof PressurizedReactionRecipe recipe
                                        ? recipe.getEnergyRequired()
                                        : FloatingLong.ZERO),
                        raw -> raw instanceof PressurizedReactionRecipe recipe
                                ? BigRational.of(recipe.getDuration())
                                : BigRational.ONE,
                        false,
                        false,
                        false,
                        false),
                "mekanism:pressurized_reaction_chamber", "mekanism:reaction");
        register(rules, new CategoryRule(
                        raw -> MekanismConfig.usage.antiprotonicNucleosynthesizer.get(),
                        raw -> raw instanceof NucleosynthesizingRecipe recipe
                                ? BigRational.of(recipe.getDuration())
                                : BigRational.ONE,
                        false,
                        false,
                        false,
                        false),
                "mekanism:antiprotonic_nucleosynthesizer", "mekanism:nucleosynthesizing");
        register(rules, fixed(() -> MekanismConfig.usage.pigmentExtractor.get(), 100L, false, false),
                "mekanism:pigment_extractor", "mekanism:pigment_extracting");
        register(rules, fixed(() -> MekanismConfig.usage.pigmentMixer.get(), 1L, false, false).everyTick(),
                "mekanism:pigment_mixer", "mekanism:pigment_mixing");
        register(rules, fixed(() -> MekanismConfig.usage.paintingMachine.get(), 200L, false, false, true),
                "mekanism:painting_machine", "mekanism:painting");
        register(rules, fixed(() -> MekanismConfig.general.spsEnergyPerInput.get(), 1L, false, false).withoutUpgrades(),
                "mekanism:sps_casing", "mekanism:sps");
        register(rules, new CategoryRule(
                        raw -> FloatingLong.ZERO,
                        raw -> BigRational.ZERO,
                        false,
                        false,
                        false,
                        true),
                "mekanism:chemical_conversion", "mekanism:infusion_conversion", "mekanism:gas_conversion");
        register(rules, fixed(() -> FloatingLong.ZERO, 1L, false, false).withoutUpgrades(),
                "mekanism:evaporating", "mekanism:thermal_evaporation_controller",
                "mekanismgenerators:gas_burning_generator");

        return Map.copyOf(rules);
    }

    private static FloatingLong electrolysisJoules(Object rawRecipe) {
        FloatingLong multiplier = rawRecipe instanceof ElectrolysisRecipe recipe
                ? recipe.getEnergyMultiplier()
                : FloatingLong.ONE;
        return MekanismConfig.general.FROM_H2.get().multiply(multiplier);
    }

    private static CategoryRule fixed(Supplier<FloatingLong> joulesPerTick,
                                      long baseTicks,
                                      boolean gasUpgrade,
                                      boolean factory) {
        return fixed(joulesPerTick, baseTicks, gasUpgrade, factory, false);
    }

    private static CategoryRule fixed(Supplier<FloatingLong> joulesPerTick,
                                      long baseTicks,
                                      boolean gasUpgrade,
                                      boolean factory,
                                      boolean stripHelperCatalysts) {
        return new CategoryRule(
                raw -> joulesPerTick.get(),
                raw -> BigRational.of(baseTicks),
                gasUpgrade,
                factory,
                stripHelperCatalysts,
                false
        );
    }

    private static void register(Map<String, CategoryRule> rules, CategoryRule rule, String... categoryIds) {
        for (String categoryId : categoryIds) {
            rules.put(categoryId, rule);
        }
    }

    private record CategoryRule(
            Function<Object, FloatingLong> joulesPerTick,
            Function<Object, BigRational> baseTicks,
            boolean gasUpgrade,
            boolean factory,
            boolean stripHelperCatalysts,
            boolean instantFree,
            OperationTiming timing,
            boolean upgradeable
    ) {
        /** A machine with a processing time that takes speed and energy upgrades. */
        CategoryRule(Function<Object, FloatingLong> joulesPerTick,
                     Function<Object, BigRational> baseTicks,
                     boolean gasUpgrade,
                     boolean factory,
                     boolean stripHelperCatalysts,
                     boolean instantFree) {
            this(joulesPerTick, baseTicks, gasUpgrade, factory, stripHelperCatalysts, instantFree,
                    OperationTiming.WHOLE_TICKS, true);
        }

        /** Works every tick and runs 2^speed operations a tick. */
        CategoryRule everyTick() {
            return new CategoryRule(joulesPerTick, baseTicks, gasUpgrade, factory, stripHelperCatalysts,
                    instantFree, OperationTiming.DOUBLING_PER_SPEED, true);
        }

        /** A multiblock with no upgrade slots (SPS, thermal evaporation). */
        CategoryRule withoutUpgrades() {
            return new CategoryRule(joulesPerTick, baseTicks, gasUpgrade, factory, stripHelperCatalysts,
                    instantFree, timing, false);
        }
    }
}
