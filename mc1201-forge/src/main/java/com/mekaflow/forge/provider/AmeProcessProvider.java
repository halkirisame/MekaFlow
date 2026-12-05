package com.mekaflow.forge.provider;

import com.mekaflow.core.math.BigRational;
import com.mekaflow.core.model.AccuracyLevel;
import com.mekaflow.core.model.AmeMachineTiming;
import com.mekaflow.core.model.AmeMachineTiming.Cycle;
import com.mekaflow.core.model.AmeMachineTiming.EmpoweredTicks;
import com.mekaflow.core.model.MachineTier;
import com.mekaflow.core.model.ProcessSpec;
import com.mekaflow.core.model.UpgradeType;
import com.mekaflow.forge.ModIntegrations;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.DoubleSupplier;

/**
 * Stage B calculator for Astral Mekanism &amp; Energistics (AME), 1.20.1 Forge.
 *
 * <p>{@code astral_mekanism} is not a compile-time dependency, so this class never imports an
 * AME, Mekanism, Minecraft or Forge type. Category ids are matched against the table below and
 * the live {@code AMEConfig.usage} values are read through reflection. Every reflective read is
 * allowed to fail: the provider then falls back to the built-in defaults below.</p>
 *
 * <p>Each rule describes the machine the category is named after (its JEI type is registered on that machine),
 * as read from the astral_mekanism 1.8.2 and 1.8.4 jars (the same for these machines); the Astral and Enchanted
 * variants of a machine behave differently and are not modelled.</p>
 *
 * <p>{@link ProcessProviderRegistry} instantiates this class reflectively and only after
 * {@link com.mekaflow.forge.ModIntegrations#ASTRAL_MEKANISM} has been confirmed present.</p>
 */
public final class AmeProcessProvider implements ModProcessProvider {

    public static final String PROVIDER_ID = "ame";
    public static final int PRIORITY = 300;

    private static final String FORMULA_ID = "ame:machine";

    private static final double DEFAULT_FE_CONVERSION_RATE = 2.5d;
    private static final double DEFAULT_MAX_UPGRADE_MULTIPLIER = 10.0d;
    private static final double DEFAULT_SPS_ENERGY_PER_INPUT = 1_000_000.0d;
    private static final double DEFAULT_EMPOWERED_MULTIPLIER = 20.0d;
    /** {@code BECompactSPS} draws {@code spsEnergyPerInput * 1000} per operation (its block's energy usage). */
    private static final double COMPACT_SPS_INPUTS_PER_OPERATION = 1000.0d;
    /** The reconstruction apparatus adds this to the recipe's energy for its energy per tick. */
    private static final double RECONSTRUCTION_EXTRA_JOULES = 2_000_000_000.0d;
    /** The reaction chamber adds the recipe's energy times this to its configured usage. */
    private static final double REACTION_RECIPE_ENERGY_FACTOR = 5.0d;

    private static final String AME_CONFIG_CLASS = "astral_mekanism.config.AMEConfig";
    private static final String MEKANISM_CONFIG_CLASS = "mekanism.common.config.MekanismConfig";

    private static final List<UpgradeType> SPEED_ENERGY_STACK = List.of(
            UpgradeType.MEKANISM_SPEED, UpgradeType.MEKANISM_ENERGY, UpgradeType.AME_STACK);
    private static final List<UpgradeType> SPEED_ENERGY = List.of(
            UpgradeType.MEKANISM_SPEED, UpgradeType.MEKANISM_ENERGY);
    /** The essential smelter and AME's energized smelting factories, one per {@code AMETier}. */
    private static final List<MachineTier> SMELTER_TIERS = smelterTiers();

    private static final Map<String, Rule> RULES = createRules();
    private static final Map<String, Optional<Field>> AME_USAGE_FIELDS = new ConcurrentHashMap<>();
    private static final Map<String, Optional<Field>> MEKANISM_FIELDS = new ConcurrentHashMap<>();
    private static final Map<String, Optional<Object>> MEKANISM_SECTIONS = new ConcurrentHashMap<>();

    private static volatile Object ameUsage;
    private static volatile boolean ameUsageResolved;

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
        Rule rule = RULES.get(normalize(context.categoryId()));
        if (rule == null) {
            return EnrichedRecipe.unknown(context);
        }
        return EnrichedRecipe.of(createSpec(rule, context.rawRecipe()), context);
    }

    private static ProcessSpec createSpec(Rule rule, Object rawRecipe) {
        if (rule.timing() == null) {
            return ProcessSpec.simple(BigRational.ONE, BigRational.ZERO, AccuracyLevel.ESTIMATED);
        }
        RecipeValues values = rule.values().read(rawRecipe);
        boolean empoweredLoaded = ModIntegrations.isLoaded(ModIntegrations.MEKANISM_EMPOWERED);
        return new ProcessSpec(
                BigRational.of(values.baseTicks()),
                joulesToFe(values.joulesPerTick(), feConversionRate()),
                MachineTier.NORMAL,
                rule.tiers(),
                empoweredLoaded ? withEmpowered(rule.upgrades()) : rule.upgrades(),
                FORMULA_ID,
                rule.timing().formula(maxUpgradeMultiplier(), empoweredLoaded ? empoweredMultiplier() : 0.0d),
                values.fromRecipe() ? AccuracyLevel.CONFIG_DERIVED : AccuracyLevel.ESTIMATED
        );
    }

    /**
     * With Mekanism: Empowered installed, AME's block types add its speed and energy upgrades wherever the Mekanism
     * ones are supported ({@code BlockMachineBuilder.changeAttributeUpgrade} via
     * {@code AMEEmpowered.getEmpoweredUpgrades}).
     */
    private static List<UpgradeType> withEmpowered(List<UpgradeType> upgrades) {
        List<UpgradeType> result = new ArrayList<>(upgrades);
        if (upgrades.contains(UpgradeType.MEKANISM_SPEED)) {
            result.add(UpgradeType.EMPOWERED_SPEED);
        }
        if (upgrades.contains(UpgradeType.MEKANISM_ENERGY)) {
            result.add(UpgradeType.EMPOWERED_ENERGY);
        }
        return List.copyOf(result);
    }

    /**
     * Mekanism: Empowered's own {@code maxUpgradeMultiplier} (20 by default), read reflectively from its Kotlin
     * config object.
     */
    private static double empoweredMultiplier() {
        try {
            Class<?> config = Class.forName("dev.lapis256.mekanism_empowered.common.config.MekEmpGeneralConfig");
            Object instance = config.getField("INSTANCE").get(null);
            double multiplier = toDouble(config.getMethod("getMaxUpgradeMultiplier").invoke(instance));
            return Double.isFinite(multiplier) && multiplier >= 1.0d ? multiplier : DEFAULT_EMPOWERED_MULTIPLIER;
        } catch (ReflectiveOperationException | LinkageError | RuntimeException exception) {
            return DEFAULT_EMPOWERED_MULTIPLIER;
        }
    }

    /**
     * Converts a live Joules/tick config value into FE/tick using the Mekanism conversion rate.
     */
    private static BigRational joulesToFe(double joulesPerTick, double feConversionRate) {
        if (!Double.isFinite(joulesPerTick) || joulesPerTick < 0.0d) {
            return BigRational.ZERO;
        }
        double fePerTick = joulesPerTick / feConversionRate;
        if (!Double.isFinite(fePerTick) || fePerTick < 0.0d) {
            return BigRational.ZERO;
        }
        return BigRational.ofDouble(fePerTick);
    }

    private static double feConversionRate() {
        double rate = mekanismValue(
                "general",
                "forgeConversionRate",
                DEFAULT_FE_CONVERSION_RATE
        );
        return Double.isFinite(rate) && rate > 0.0d ? rate : DEFAULT_FE_CONVERSION_RATE;
    }

    private static double maxUpgradeMultiplier() {
        double multiplier = mekanismValue(
                "general",
                "maxUpgradeMultiplier",
                DEFAULT_MAX_UPGRADE_MULTIPLIER
        );
        return Double.isFinite(multiplier) && multiplier >= 1.0d
                ? multiplier
                : DEFAULT_MAX_UPGRADE_MULTIPLIER;
    }

    private static double compactSpsJoulesPerTick() {
        double value = mekanismValue(
                "general",
                "spsEnergyPerInput",
                DEFAULT_SPS_ENERGY_PER_INPUT
        );
        double perInput = Double.isFinite(value) && value >= 0.0d ? value : DEFAULT_SPS_ENERGY_PER_INPUT;
        return perInput * COMPACT_SPS_INPUTS_PER_OPERATION;
    }

    /**
     * Reads a public {@code CachedFloatingLongValue}/{@code CachedIntValue} field from a
     * Mekanism config section. Any missing class, field or API shape yields the fallback.
     */
    private static double mekanismValue(String sectionName, String fieldName, double fallback) {
        Object section = mekanismSection(sectionName);
        if (section == null) {
            return fallback;
        }
        Field field = mekanismField(section.getClass(), sectionName, fieldName);
        return field == null ? fallback : readCachedDouble(section, field, fallback);
    }

    private static Object mekanismSection(String sectionName) {
        return MEKANISM_SECTIONS.computeIfAbsent(sectionName, key -> {
            try {
                Class<?> configClass = Class.forName(MEKANISM_CONFIG_CLASS);
                return Optional.ofNullable(configClass.getField(key).get(null));
            } catch (ReflectiveOperationException | LinkageError | RuntimeException exception) {
                return Optional.empty();
            }
        }).orElse(null);
    }

    private static Field mekanismField(Class<?> sectionClass, String sectionName, String fieldName) {
        String cacheKey = sectionName + '#' + fieldName;
        return MEKANISM_FIELDS.computeIfAbsent(cacheKey, ignored -> {
            try {
                return Optional.of(sectionClass.getField(fieldName));
            } catch (NoSuchFieldException exception) {
                return Optional.empty();
            }
        }).orElse(null);
    }

    /**
     * Reads a public {@code CachedFloatingLongValue} from {@code AMEConfig.usage}.
     */
    private static double ameJoules(String fieldName, double fallback) {
        Object usage = ameUsage();
        if (usage == null) {
            return fallback;
        }
        Field field = AME_USAGE_FIELDS.computeIfAbsent(fieldName, ignored -> {
            try {
                return Optional.of(usage.getClass().getField(fieldName));
            } catch (NoSuchFieldException exception) {
                return Optional.empty();
            }
        }).orElse(null);
        return field == null ? fallback : readCachedDouble(usage, field, fallback);
    }

    private static Object ameUsage() {
        if (ameUsageResolved) {
            return ameUsage;
        }
        synchronized (AmeProcessProvider.class) {
            if (!ameUsageResolved) {
                try {
                    Class<?> configClass = Class.forName(AME_CONFIG_CLASS);
                    ameUsage = configClass.getField("usage").get(null);
                } catch (ReflectiveOperationException | LinkageError | RuntimeException exception) {
                    ameUsage = null;
                }
                ameUsageResolved = true;
            }
        }
        return ameUsage;
    }

    private static double readCachedDouble(Object owner, Field field, double fallback) {
        try {
            Object cached = field.get(owner);
            if (cached == null) {
                return fallback;
            }
            Object value = cached.getClass().getMethod("get").invoke(cached);
            double numeric = toDouble(value);
            return Double.isFinite(numeric) && numeric >= 0.0d ? numeric : fallback;
        } catch (ReflectiveOperationException | RuntimeException exception) {
            return fallback;
        }
    }

    private static double toDouble(Object value) throws ReflectiveOperationException {
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        if (value == null) {
            throw new IllegalStateException("Config value is null");
        }
        Object converted = value.getClass().getMethod("doubleValue").invoke(value);
        if (converted instanceof Number number) {
            return number.doubleValue();
        }
        throw new IllegalStateException("Config value is not numeric");
    }

    /**
     * A number from the recipe object, through a public no-argument method or a field of that name;
     * {@code null} when the object has neither.
     */
    private static Double recipeNumber(Object recipe, String methodName, String fieldName) {
        if (recipe == null) {
            return null;
        }
        try {
            if (methodName != null) {
                return toDouble(recipe.getClass().getMethod(methodName).invoke(recipe));
            }
            Field field = findField(recipe.getClass(), fieldName);
            return field == null ? null : toDouble(field.get(recipe));
        } catch (ReflectiveOperationException | LinkageError | RuntimeException exception) {
            return null;
        }
    }

    private static Field findField(Class<?> type, String name) {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            try {
                Field field = current.getDeclaredField(name);
                field.setAccessible(true);
                return field;
            } catch (NoSuchFieldException ignored) {
                // look in the superclass
            }
        }
        return null;
    }

    private static String normalize(String categoryId) {
        return categoryId == null ? "" : categoryId.trim();
    }

    private static List<MachineTier> smelterTiers() {
        List<MachineTier> tiers = new ArrayList<>();
        tiers.add(MachineTier.NORMAL);
        for (MachineTier tier : MachineTier.AME_FACTORY_TIERS) {
            if (tier.id().startsWith("ame:")) {
                tiers.add(tier);
            }
        }
        return List.copyOf(tiers);
    }

    private static Map<String, Rule> createRules() {
        Map<String, Rule> rules = new HashMap<>();

        // BEFluidInfuser: no required ticks, 5 << speed operations a tick
        register(rules, rule(fixed(1L, () -> ameJoules("fluidInfuser", 200.0d)),
                        new AmeMachineTiming(Cycle.ONE_TICK, 5, UpgradeType.MEKANISM_SPEED, true,
                                EmpoweredTicks.NONE, true), SPEED_ENERGY),
                "astral_mekanism:fluid_infuser_recipe",
                "astral_mekanism:fluid_infuser",
                "astral_mekanism:astral_fluid_infuser");

        // BEAstralCrafter (registered as essential_crafter): Mekanism progress machine, 100 ticks, only
        // radioactive sealing installable
        register(rules, rule(fixed(100L, () -> ameJoules("essentialCrafter", 50.0d)),
                        new AmeMachineTiming(Cycle.WHOLE_TICKS, 1, null, false), List.of()),
                "astral_mekanism:essential_crafter",
                "astral_mekanism:astral_crafting",
                "astral_mekanism:astral_crafter");

        // BETransformer: 10 ticks for both its own recipes and AE2 transform recipes
        register(rules, rule(fixed(10L, () -> ameJoules("transformer", 50.0d)),
                        new AmeMachineTiming(Cycle.WHOLE_TICKS, 1, UpgradeType.AME_STACK, true,
                                EmpoweredTicks.MEKANISM, true), SPEED_ENERGY_STACK),
                "astral_mekanism:mekanical_transform",
                "astral_mekanism:transformer",
                "astral_mekanism:astral_transformer",
                "astral_mekanism:transform",
                "astral_mekanism:ae2_transform");

        // BEGreenHouse: the recipe's requiredTicks, shortened by speed
        register(rules, rule(raw -> recipeTicks(raw, null, "requiredTicks", 1200L,
                                ameJoules("greenHouse", 50.0d)),
                        new AmeMachineTiming(Cycle.WHOLE_TICKS, 1, UpgradeType.AME_STACK, true,
                                EmpoweredTicks.AME, false), SPEED_ENERGY_STACK),
                "astral_mekanism:crop_soil",
                "astral_mekanism:crop_soil_fluid",
                "astral_mekanism:green_house",
                "astral_mekanism:astral_green_house",
                "astral_mekanism:enchanted_green_house");

        // BECompactSPS: 2 << hyper speed operations a tick, no speed or energy upgrades
        register(rules, rule(fixed(1L, AmeProcessProvider::compactSpsJoulesPerTick),
                        new AmeMachineTiming(Cycle.ONE_TICK, 2, UpgradeType.AME_HYPER_SPEED, false),
                        List.of(UpgradeType.AME_HYPER_SPEED)),
                "astral_mekanism:sps_recipe",
                "astral_mekanism:sps",
                "astral_mekanism:compact_sps",
                "astral_mekanism:astral_sps",
                "astral_mekanism:enchanted_sps");

        // BEInterstellarAntineutronicMatterReconstructionApparatus: the recipe's duration and energy, stardust speed
        register(rules, rule(AmeProcessProvider::reconstructionValues,
                        new AmeMachineTiming(Cycle.STARDUST, 1, UpgradeType.AME_STARDUST_SPEED, false),
                        List.of(UpgradeType.AME_STARDUST_SPEED)),
                "astral_mekanism:reconstruction",
                "astral_mekanism:interstellar_antineutronic_matter_reconstruction_apparatus");

        // BEInfusingCondensentrator: no required ticks, 100 << speed operations a tick, greenHouse usage
        register(rules, rule(fixed(1L, () -> ameJoules("greenHouse", 50.0d)),
                        new AmeMachineTiming(Cycle.ONE_TICK, 100, UpgradeType.MEKANISM_SPEED, true,
                                EmpoweredTicks.NONE, true), SPEED_ENERGY),
                "astral_mekanism:infusing_condense",
                "astral_mekanism:infusing_condensentrator",
                "astral_mekanism:astral_infusing_condensentrator",
                "astral_mekanism:enchanted_infusing_condensentrator");

        // BEItemCompressor / BEItemUnzipper / BEGasConverter: Integer.MAX_VALUE operations a tick, no energy
        Rule unbounded = rule(fixed(1L, () -> 0.0d),
                new AmeMachineTiming(Cycle.ONE_TICK, Integer.MAX_VALUE, null, false), List.of());
        register(rules, unbounded,
                "astral_mekanism:item_compressing",
                "astral_mekanism:item_compressor",
                "astral_mekanism:item_unzipping",
                "astral_mekanism:item_unzipper",
                "astral_mekanism:gas_conversion",
                "astral_mekanism:ame_gas_conversion",
                "astral_mekanism:gas_converter");

        // BEEssentialEnergizedSmelter and BEEnergizedSmeltingFactory: 200 ticks, Mekanism's energizedSmelter usage
        register(rules, new Rule(
                        fixed(200L, () -> mekanismValue("usage", "energizedSmelter", 50.0d)),
                        new AmeMachineTiming(Cycle.WHOLE_TICKS, 1, UpgradeType.AME_STACK, true,
                                EmpoweredTicks.AME, false),
                        SPEED_ENERGY_STACK,
                        SMELTER_TIERS),
                "astral_mekanism:essential_smelting",
                "astral_mekanism:essential_smelter",
                "astral_mekanism:essential_energized_smelter",
                "astral_mekanism:astral_energized_smelter");

        // BEMekanicalComposter: 1 << speed operations a tick, no energy
        register(rules, rule(fixed(1L, () -> 0.0d),
                        new AmeMachineTiming(Cycle.ONE_TICK, 1, UpgradeType.MEKANISM_SPEED, false,
                                EmpoweredTicks.NONE, true),
                        List.of(UpgradeType.MEKANISM_SPEED)),
                "astral_mekanism:mekanical_composter",
                "astral_mekanism:astral_composter");

        // BEMekanicalCharger: 10 ticks
        register(rules, rule(fixed(10L, () -> ameJoules("mekanicalCherger", 50.0d)),
                        new AmeMachineTiming(Cycle.WHOLE_TICKS, 1, UpgradeType.AME_STACK, true,
                                EmpoweredTicks.AME, true), SPEED_ENERGY_STACK),
                "astral_mekanism:mekanical_charger",
                "astral_mekanism:astral_mekanical_charger");

        // BEMekanicalInscriber: 80 ticks
        register(rules, rule(fixed(80L, () -> ameJoules("mekanicalInscriber", 50.0d)),
                        new AmeMachineTiming(Cycle.WHOLE_TICKS, 1, UpgradeType.AME_STACK, true,
                                EmpoweredTicks.AME, false), SPEED_ENERGY_STACK),
                "astral_mekanism:mekanical_inscriber",
                "astral_mekanism:astral_mekanical_inscriber");

        // BEEssentialReactionChamber: 10 ticks, configured usage plus the recipe's energy * 5
        register(rules, rule(raw -> reactionChamberValues(raw),
                        new AmeMachineTiming(Cycle.WHOLE_TICKS, 1, UpgradeType.AME_STACK, true,
                                EmpoweredTicks.AME, true), SPEED_ENERGY_STACK),
                "astral_mekanism:aae_reaction_chamber",
                "astral_mekanism:essential_reaction_chamber",
                "astral_mekanism:astral_reaction_chamber");

        Rule generator = new Rule(raw -> new RecipeValues(1L, 0.0d, false), null, List.of(),
                List.of(MachineTier.NORMAL));
        register(rules, generator,
                "astral_mekanism:fusion_reactor",
                "astral_mekanism:astral_compact_fusion_reactor",
                "astral_mekanism:naquadah_reactor",
                "astral_mekanism:astral_compact_naquadah_reactor",
                "astral_mekanism:gas_burning",
                "mekanismgenerators:gas_burning_generator");

        return Map.copyOf(rules);
    }

    private static RecipeValues recipeTicks(Object raw, String method, String field, long fallbackTicks,
                                            double joulesPerTick) {
        Double ticks = recipeNumber(raw, method, field);
        boolean found = ticks != null && ticks >= 1.0d;
        return new RecipeValues(found ? ticks.longValue() : fallbackTicks, joulesPerTick, found);
    }

    private static RecipeValues reconstructionValues(Object raw) {
        Double duration = recipeNumber(raw, "getDuration", null);
        Double energy = recipeNumber(raw, "getEnergyRequired", null);
        boolean found = duration != null && duration >= 1.0d && energy != null && energy >= 0.0d;
        long ticks = found ? duration.longValue() : 1L;
        double joules = (found ? energy : 0.0d) + RECONSTRUCTION_EXTRA_JOULES;
        return new RecipeValues(ticks, joules, found);
    }

    private static RecipeValues reactionChamberValues(Object raw) {
        double usage = ameJoules("aaeReactionChamber", 1.0d);
        Double energy = recipeNumber(raw, "getEnergy", null);
        boolean found = energy != null && energy >= 0.0d;
        return new RecipeValues(10L, usage + (found ? energy * REACTION_RECIPE_ENERGY_FACTOR : 0.0d), found);
    }

    private static ValueReader fixed(long baseTicks, DoubleSupplier joulesPerTick) {
        return raw -> new RecipeValues(baseTicks, joulesPerTick.getAsDouble(), true);
    }

    private static Rule rule(ValueReader values, AmeMachineTiming timing, List<UpgradeType> upgrades) {
        return new Rule(values, timing, upgrades, List.of(MachineTier.NORMAL));
    }

    private static void register(Map<String, Rule> rules, Rule rule, String... categoryIds) {
        for (String categoryId : categoryIds) {
            rules.put(categoryId, rule);
        }
    }

    @FunctionalInterface
    private interface ValueReader {
        RecipeValues read(Object rawRecipe);
    }

    /**
     * @param fromRecipe false when a value the recipe should give could not be read and a stand-in was used
     */
    private record RecipeValues(long baseTicks, double joulesPerTick, boolean fromRecipe) {
    }

    /**
     * @param timing null for a generator, which is given no time or energy here
     */
    private record Rule(
            ValueReader values,
            AmeMachineTiming timing,
            List<UpgradeType> upgrades,
            List<MachineTier> tiers
    ) {
    }
}
