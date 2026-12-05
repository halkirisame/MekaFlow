package com.mekaflow.neoforge.provider;

import com.mekaflow.core.math.BigRational;
import com.mekaflow.core.model.AccuracyLevel;
import com.mekaflow.core.model.MachineTier;
import com.mekaflow.core.model.OperationTiming;
import com.mekaflow.core.model.ProcessSpec;
import com.mekaflow.core.model.UpgradeFormulas;
import com.mekaflow.core.model.UpgradeType;

import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.DoubleSupplier;

/**
 * Stage B calculator for Astral Mekanism &amp; Energistics (AME).
 *
 * <p>{@code astral_mekanism} is not a compile-time dependency, so this class never imports an
 * AME, Mekanism, Minecraft or NeoForge type. Category ids are matched against the table below and
 * the live {@code AMEConfig.usage} values are read through reflection. Every reflective read is
 * allowed to fail: the provider then falls back to the built-in defaults below.</p>
 *
 * <p>No 1.21.1 AME release exists yet. The reflection boundary therefore keeps working unchanged
 * if a future 1.21.1 build appears. {@link ProcessProviderRegistry} instantiates this class
 * reflectively and only after {@link com.mekaflow.neoforge.ModIntegrations#ASTRAL_MEKANISM} has
 * been confirmed present.</p>
 */
public final class AmeProcessProvider implements ModProcessProvider {

    public static final String PROVIDER_ID = "ame";
    public static final int PRIORITY = 300;

    private static final int MAX_UPGRADES = 8;
    private static final String FACTORY_FORMULA_ID = "ame:exponential";

    private static final double DEFAULT_FE_CONVERSION_RATE = 2.5d;
    private static final double DEFAULT_MAX_UPGRADE_MULTIPLIER = 10.0d;
    private static final double DEFAULT_SPS_ENERGY_PER_INPUT = 1_000_000.0d;

    private static final String AME_CONFIG_CLASS = "astral_mekanism.config.AMEConfig";
    private static final String MEKANISM_CONFIG_CLASS = "mekanism.common.config.MekanismConfig";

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
        return EnrichedRecipe.of(createSpec(rule), context);
    }

    private static ProcessSpec createSpec(Rule rule) {
        if (rule.kind() == RuleKind.GENERATOR) {
            return ProcessSpec.simple(rule.baseTicks(), BigRational.ZERO, rule.accuracy());
        }

        BigRational baseFePerTick = joulesToFe(rule.joulesPerTick().getAsDouble(), feConversionRate());
        List<UpgradeType> upgrades = rule.kind() == RuleKind.SPS
                ? List.of(
                        UpgradeType.MEKANISM_SPEED,
                        UpgradeType.MEKANISM_ENERGY,
                        UpgradeType.AME_STACK,
                        UpgradeType.AME_HYPER_SPEED
                )
                : List.of(
                        UpgradeType.MEKANISM_SPEED,
                        UpgradeType.MEKANISM_ENERGY,
                        UpgradeType.AME_STACK
                );

        return new ProcessSpec(
                rule.baseTicks(),
                baseFePerTick,
                MachineTier.NORMAL,
                MachineTier.AME_FACTORY_TIERS,
                upgrades,
                FACTORY_FORMULA_ID,
                UpgradeFormulas.exponentialMekanism(
                        maxUpgradeMultiplier(),
                        MAX_UPGRADES,
                        MAX_UPGRADES,
                        MAX_UPGRADES,
                        false,
                        true,
                        upgrades.contains(UpgradeType.AME_HYPER_SPEED),
                        OperationTiming.FRACTIONAL
                ),
                rule.accuracy()
        );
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

    private static double spsJoulesPerTick() {
        double value = mekanismValue(
                "general",
                "spsEnergyPerInput",
                DEFAULT_SPS_ENERGY_PER_INPUT
        );
        return Double.isFinite(value) && value >= 0.0d
                ? value
                : DEFAULT_SPS_ENERGY_PER_INPUT;
    }

    /**
     * Reads a public cached config field from a Mekanism config section. Any missing class,
     * field or API shape yields the fallback.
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
     * Reads a public cached value from {@code AMEConfig.usage}.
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

    private static String normalize(String categoryId) {
        return categoryId == null ? "" : categoryId.trim();
    }

    private static Map<String, Rule> createRules() {
        Map<String, Rule> rules = new HashMap<>();

        Rule fluidInfuser = factory(() -> ameJoules("fluidInfuser", 200.0d), 200L);
        register(rules, fluidInfuser,
                "astral_mekanism:fluid_infuser_recipe",
                "astral_mekanism:fluid_infuser",
                "astral_mekanism:astral_fluid_infuser");

        Rule astralCrafting = factory(() -> ameJoules("essentialCrafter", 50.0d), 200L);
        register(rules, astralCrafting,
                "astral_mekanism:astral_crafting",
                "astral_mekanism:astral_crafter");

        Rule mekanicalTransform = factory(() -> ameJoules("transformer", 50.0d), 200L);
        register(rules, mekanicalTransform,
                "astral_mekanism:mekanical_transform",
                "astral_mekanism:transformer",
                "astral_mekanism:astral_transformer");

        Rule cropSoil = factory(() -> ameJoules("greenHouse", 50.0d), 200L);
        register(rules, cropSoil,
                "astral_mekanism:crop_soil",
                "astral_mekanism:crop_soil_fluid",
                "astral_mekanism:green_house",
                "astral_mekanism:astral_green_house",
                "astral_mekanism:enchanted_green_house");

        Rule sps = sps(AmeProcessProvider::spsJoulesPerTick, 1L);
        register(rules, sps,
                "astral_mekanism:sps_recipe",
                "astral_mekanism:sps",
                "astral_mekanism:compact_sps",
                "astral_mekanism:astral_sps",
                "astral_mekanism:enchanted_sps");

        Rule reconstruction = factory(() -> ameJoules("transformer", 50.0d), 200L);
        register(rules, reconstruction,
                "astral_mekanism:reconstruction",
                "astral_mekanism:interstellar_antineutronic_matter_reconstruction_apparatus");

        Rule infusingCondense = factory(() -> ameJoules("greenHouse", 50.0d), 200L);
        register(rules, infusingCondense,
                "astral_mekanism:infusing_condense",
                "astral_mekanism:infusing_condensentrator",
                "astral_mekanism:astral_infusing_condensentrator",
                "astral_mekanism:enchanted_infusing_condensentrator");

        Rule itemCompressing = factory(() -> ameJoules("transformer", 50.0d), 200L);
        register(rules, itemCompressing,
                "astral_mekanism:item_compressing",
                "astral_mekanism:item_compressor");

        Rule itemUnzipping = factory(() -> ameJoules("transformer", 50.0d), 200L);
        register(rules, itemUnzipping,
                "astral_mekanism:item_unzipping",
                "astral_mekanism:item_unzipper");

        Rule gasConversion = factory(() -> ameJoules("transformer", 50.0d), 200L);
        register(rules, gasConversion,
                "astral_mekanism:gas_conversion",
                "astral_mekanism:ame_gas_conversion",
                "astral_mekanism:gas_converter");

        Rule essentialSmelting = factory(() -> ameJoules("transformer", 50.0d), 200L);
        register(rules, essentialSmelting,
                "astral_mekanism:essential_smelting",
                "astral_mekanism:essential_smelter",
                "astral_mekanism:essential_energized_smelter",
                "astral_mekanism:astral_energized_smelter");

        Rule mekanicalComposter = factory(() -> ameJoules("greenHouse", 50.0d), 200L);
        register(rules, mekanicalComposter,
                "astral_mekanism:mekanical_composter",
                "astral_mekanism:astral_composter");

        Rule mekanicalCharger = factory(() -> ameJoules("mekanicalCherger", 50.0d), 50L);
        register(rules, mekanicalCharger,
                "astral_mekanism:mekanical_charger",
                "astral_mekanism:astral_mekanical_charger");

        Rule mekanicalInscriber = factory(() -> ameJoules("mekanicalInscriber", 50.0d), 116L);
        register(rules, mekanicalInscriber,
                "astral_mekanism:mekanical_inscriber",
                "astral_mekanism:astral_mekanical_inscriber");

        Rule reactionChamber = factory(() -> ameJoules("aaeReactionChamber", 1.0d), 200L);
        register(rules, reactionChamber,
                "astral_mekanism:aae_reaction_chamber",
                "astral_mekanism:essential_reaction_chamber",
                "astral_mekanism:astral_reaction_chamber");

        Rule transform = estimatedFactory(() -> ameJoules("transformer", 50.0d), 20L);
        register(rules, transform,
                "astral_mekanism:transform",
                "astral_mekanism:ae2_transform");

        register(rules, generator(), "astral_mekanism:fusion_reactor");
        register(rules, generator(), "astral_mekanism:astral_compact_fusion_reactor");
        register(rules, generator(), "astral_mekanism:naquadah_reactor");
        register(rules, generator(), "astral_mekanism:astral_compact_naquadah_reactor");
        register(rules, generator(), "astral_mekanism:gas_burning");
        register(rules, generator(), "mekanismgenerators:gas_burning_generator");

        return Map.copyOf(rules);
    }

    private static Rule factory(DoubleSupplier joulesPerTick, long baseTicks) {
        return new Rule(
                joulesPerTick,
                BigRational.of(baseTicks),
                RuleKind.FACTORY,
                AccuracyLevel.CONFIG_DERIVED
        );
    }

    private static Rule estimatedFactory(DoubleSupplier joulesPerTick, long baseTicks) {
        return new Rule(
                joulesPerTick,
                BigRational.of(baseTicks),
                RuleKind.FACTORY,
                AccuracyLevel.ESTIMATED
        );
    }

    private static Rule sps(DoubleSupplier joulesPerTick, long baseTicks) {
        return new Rule(
                joulesPerTick,
                BigRational.of(baseTicks),
                RuleKind.SPS,
                AccuracyLevel.CONFIG_DERIVED
        );
    }

    private static Rule generator() {
        return new Rule(
                () -> 0.0d,
                BigRational.ONE,
                RuleKind.GENERATOR,
                AccuracyLevel.ESTIMATED
        );
    }

    private static void register(Map<String, Rule> rules, Rule rule, String... categoryIds) {
        for (String categoryId : categoryIds) {
            rules.put(categoryId, rule);
        }
    }

    private enum RuleKind {
        FACTORY,
        SPS,
        GENERATOR
    }

    private record Rule(
            DoubleSupplier joulesPerTick,
            BigRational baseTicks,
            RuleKind kind,
            AccuracyLevel accuracy
    ) {
    }
}
