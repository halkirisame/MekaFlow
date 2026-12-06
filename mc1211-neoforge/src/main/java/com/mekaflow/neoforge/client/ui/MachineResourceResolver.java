package com.mekaflow.neoforge.client.ui;

import com.mekaflow.core.graph.FlowGraph;
import com.mekaflow.core.graph.FlowNode;
import com.mekaflow.core.graph.MachineRequirement;
import com.mekaflow.core.graph.NodeKind;
import com.mekaflow.core.math.BigRational;
import com.mekaflow.core.math.QuantityFormatter;
import com.mekaflow.core.model.AccuracyLevel;
import com.mekaflow.core.model.IngredientSlot;
import com.mekaflow.core.model.MachineTier;
import com.mekaflow.core.model.NormalizedRecipe;
import com.mekaflow.core.model.ResourceKey;
import com.mekaflow.core.model.ResourceKind;
import com.mekaflow.core.model.UpgradeType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Resolves craftable machine item keys for recipe lookup / machine flowcharts and formats
 * localized UI names for tiers, node kinds, upgrades, accuracy badges, and recipe summaries.
 *
 * <p>Item lookups and localized names are cached against the active {@link Language} instance so
 * per-frame rendering avoids registry queries and repeated {@link ItemStack} allocations.</p>
 */
public final class MachineResourceResolver {

    private static final Map<String, String> MEKANISM_FACTORY_SUFFIX = Map.ofEntries(
            Map.entry("mekanism:enriching", "enriching_factory"),
            Map.entry("mekanism:enrichment_chamber", "enriching_factory"),
            Map.entry("mekanism:crushing", "crushing_factory"),
            Map.entry("mekanism:crusher", "crushing_factory"),
            Map.entry("mekanism:smelting", "smelting_factory"),
            Map.entry("mekanism:energized_smelter", "smelting_factory"),
            Map.entry("mekanism:combining", "combining_factory"),
            Map.entry("mekanism:combiner", "combining_factory"),
            Map.entry("mekanism:metallurgic_infusing", "infusing_factory"),
            Map.entry("mekanism:metallurgic_infuser", "infusing_factory"),
            Map.entry("mekanism:sawing", "sawing_factory"),
            Map.entry("mekanism:precision_sawmill", "sawing_factory"),
            Map.entry("mekanism:compressing", "compressing_factory"),
            Map.entry("mekanism:osmium_compressor", "compressing_factory"),
            Map.entry("mekanism:purifying", "purifying_factory"),
            Map.entry("mekanism:purification_chamber", "purifying_factory"),
            Map.entry("mekanism:injecting", "injecting_factory"),
            Map.entry("mekanism:chemical_injection_chamber", "injecting_factory")
    );

    private static final Map<String, Optional<ResourceKey>> ITEM_CACHE = new HashMap<>(128);
    private static final Map<String, String> LANG_CACHE = new HashMap<>(64);
    @Nullable
    private static Language cachedLanguage;

    private MachineResourceResolver() {
    }

    private static void ensureLanguageFresh() {
        Language current = Language.getInstance();
        if (current != cachedLanguage) {
            ITEM_CACHE.clear();
            LANG_CACHE.clear();
            cachedLanguage = current;
        }
    }

    private static String trCached(String key) {
        ensureLanguageFresh();
        return LANG_CACHE.computeIfAbsent(key, k -> Component.translatable(k).getString());
    }

    @Nullable
    public static ResourceKey resolveForNode(@Nullable FlowNode node) {
        if (node == null || node.recipe() == null) {
            return null;
        }
        return resolve(node.recipe().categoryId(), node.recipe().machineIconKey(), node.appliedTier());
    }

    @Nullable
    public static ResourceKey resolveForRequirement(@Nullable FlowGraph graph,
                                                    @Nullable MachineRequirement machine) {
        if (machine == null) {
            return null;
        }
        ResourceKey iconKey = null;
        if (graph != null) {
            for (FlowNode node : graph.nodes().values()) {
                if (node.recipe() != null && machine.categoryId().equals(node.recipe().categoryId())) {
                    iconKey = node.recipe().machineIconKey();
                    if (iconKey != null && iconKey.kind() == ResourceKind.ITEM) {
                        break;
                    }
                }
            }
        }
        return resolve(machine.categoryId(), iconKey, machine.tier());
    }

    @Nullable
    public static ResourceKey resolve(@Nullable String categoryId,
                                      @Nullable ResourceKey machineIconKey,
                                      @Nullable MachineTier tier) {
        if (categoryId != null && tier != null) {
            ResourceKey tiered = resolveTieredFactoryItem(categoryId, tier);
            if (tiered != null) {
                return tiered;
            }
        }
        if (machineIconKey != null && machineIconKey.kind() == ResourceKind.ITEM) {
            return machineIconKey;
        }
        if (categoryId != null) {
            ResourceKey byCategory = lookupItem(categoryId);
            if (byCategory != null) {
                return byCategory;
            }
        }
        return machineIconKey;
    }

    @Nullable
    private static ResourceKey resolveTieredFactoryItem(String categoryId, MachineTier tier) {
        String tierId = tier.id().toLowerCase(Locale.ROOT);
        if (tierId.equals("normal")) {
            return null;
        }
        String suffix = MEKANISM_FACTORY_SUFFIX.get(categoryId.toLowerCase(Locale.ROOT));
        if (suffix == null) {
            return null;
        }
        return lookupItem("mekanism:" + tierId + "_" + suffix);
    }

    @Nullable
    private static ResourceKey lookupItem(String idText) {
        ensureLanguageFresh();
        Optional<ResourceKey> cached = ITEM_CACHE.get(idText);
        if (cached != null) {
            return cached.orElse(null);
        }
        ResourceKey resolved = lookupItemUncached(idText);
        ITEM_CACHE.put(idText, Optional.ofNullable(resolved));
        return resolved;
    }

    @Nullable
    private static ResourceKey lookupItemUncached(String idText) {
        ResourceLocation location = ResourceLocation.tryParse(idText);
        if (location == null) {
            return null;
        }
        Item item = BuiltInRegistries.ITEM.get(location);
        if (item == null || item == Items.AIR) {
            return null;
        }
        String name = new ItemStack(item).getHoverName().getString();
        return ResourceKey.item(location.toString(), name);
    }

    public static String tierName(@Nullable MachineTier tier) {
        if (tier == null) {
            return trCached("screen.mekaflow.tier.normal");
        }
        return switch (tier.id().toLowerCase(Locale.ROOT)) {
            case "normal" -> trCached("screen.mekaflow.tier.normal");
            case "basic" -> trCached("screen.mekaflow.tier.basic");
            case "advanced" -> trCached("screen.mekaflow.tier.advanced");
            case "elite" -> trCached("screen.mekaflow.tier.elite");
            case "ultimate" -> trCached("screen.mekaflow.tier.ultimate");
            default -> tier.displayName();
        };
    }

    public static String kindName(NodeKind kind) {
        return trCached("screen.mekaflow.kind." + kind.name().toLowerCase(Locale.ROOT));
    }

    public static String accuracyName(AccuracyLevel accuracy) {
        return trCached("screen.mekaflow.accuracy." + accuracy.name().toLowerCase(Locale.ROOT));
    }

    public static String upgradeName(UpgradeType upgrade) {
        String id = upgrade.id().toLowerCase(Locale.ROOT);
        if (id.contains("stardust_speed")) {
            return trCached("screen.mekaflow.upgrade.stardust_speed");
        }
        if (id.contains("hyper_speed")) {
            return trCached("screen.mekaflow.upgrade.hyper_speed");
        }
        if (id.contains("empowered_speed")) {
            return trCached("screen.mekaflow.upgrade.empowered_speed");
        }
        if (id.contains("empowered_energy")) {
            return trCached("screen.mekaflow.upgrade.empowered_energy");
        }
        if (id.contains("speed")) {
            return trCached("screen.mekaflow.upgrade.speed");
        }
        if (id.contains("energy")) {
            return trCached("screen.mekaflow.upgrade.energy");
        }
        if (id.contains("gas") || id.contains("chemical")) {
            return trCached("screen.mekaflow.upgrade.gas");
        }
        if (id.contains("stack")) {
            return trCached("screen.mekaflow.upgrade.stack");
        }
        String name = upgrade.displayName();
        int space = name.indexOf(' ');
        return space > 0 ? name.substring(0, space) : name;
    }

    /**
     * Builds a compact human-readable I/O summary such as "濃縮黒曜石 x1 → 80 mB" for the alternate
     * recipe picker so enrichment/conversion options are immediately distinguishable.
     */
    public static String recipeIoSummary(NormalizedRecipe recipe, @Nullable ResourceKey target) {
        StringBuilder sb = new StringBuilder();
        int shown = 0;
        for (IngredientSlot slot : recipe.inputs()) {
            if (slot.catalyst()) {
                continue;
            }
            if (shown >= 2) {
                sb.append(" +\u2026");
                break;
            }
            if (shown > 0) {
                sb.append(" + ");
            }
            ResourceKey in = slot.primaryCandidate();
            sb.append(in.displayName());
            if (!slot.amount().equals(BigRational.ONE) || in.kind().isFluidLike()) {
                sb.append(' ').append(formatAmount(in, slot.amount()));
            }
            shown++;
        }
        if (shown == 0) {
            return recipe.recipeId();
        }
        // A resource can sit in several output slots (EMI keeps one per chance); show the sum the solver uses
        ResourceKey shownOut = null;
        if (target != null && recipe.expectedOutputOf(target).isPositive()) {
            shownOut = target;
        } else if (!recipe.outputs().isEmpty()) {
            shownOut = recipe.outputs().get(0).resource();
        }
        if (shownOut != null) {
            sb.append(" \u2192 ").append(formatAmount(shownOut, recipe.expectedOutputOf(shownOut)));
        }
        return sb.toString();
    }

    public static String formatAmount(ResourceKey key, BigRational amount) {
        return key.kind().isFluidLike()
                ? QuantityFormatter.formatFluidMb(amount)
                : QuantityFormatter.formatCount(amount);
    }
}
