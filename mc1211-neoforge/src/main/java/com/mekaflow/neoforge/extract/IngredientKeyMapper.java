package com.mekaflow.neoforge.extract;

import com.mekaflow.core.math.BigRational;
import com.mekaflow.core.model.ResourceKey;
import com.mekaflow.core.model.ResourceKind;
import com.mekaflow.neoforge.ModIntegrations;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import net.neoforged.neoforge.fluids.FluidStack;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Converts Minecraft ingredients into canonical {@link ResourceKey} values.
 *
 * <p>Item variants are normalised so that unrelated component data such as damage, display names
 * and repair costs never causes the same logical resource to split into multiple chart nodes.
 * Only potion contents and stored enchantments participate in the variant hash.</p>
 *
 * <p>Mekanism is optional. The actual chemical conversion lives in
 * {@link MekanismChemicalBridge} and is only touched after the runtime presence check, so
 * loading this class never requires Mekanism to be installed.</p>
 */
public final class IngredientKeyMapper {

    private IngredientKeyMapper() {
    }

    /**
     * A mapped resource plus the exact amount observed in the source ingredient.
     */
    public record Conversion(ResourceKey key, BigRational amount) {

        public Conversion {
            key = Objects.requireNonNull(key, "key");
            amount = Objects.requireNonNull(amount, "amount");
            if (!amount.isPositive()) {
                throw new IllegalArgumentException("Conversion amount must be positive");
            }
        }
    }

    public static Optional<Conversion> fromItemStack(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return Optional.empty();
        }
        ResourceLocation id = BuiltInRegistries.ITEM.getKey(stack.getItem());
        if (id == null) {
            return Optional.empty();
        }
        ResourceKey key = new ResourceKey(
                ResourceKind.ITEM,
                id.toString(),
                variantHash(stack),
                stack.getHoverName().getString()
        );
        return Optional.of(new Conversion(key, BigRational.of(Math.max(1, stack.getCount()))));
    }

    public static Optional<Conversion> fromFluidStack(FluidStack stack) {
        if (stack == null || stack.isEmpty()) {
            return Optional.empty();
        }
        ResourceLocation id = BuiltInRegistries.FLUID.getKey(stack.getFluid());
        if (id == null) {
            return Optional.empty();
        }
        ResourceKey key = new ResourceKey(
                ResourceKind.FLUID,
                id.toString(),
                "",
                stack.getHoverName().getString()
        );
        return Optional.of(new Conversion(key, BigRational.of(Math.max(1L, stack.getAmount()))));
    }

    /**
     * Delegates to the isolated Mekanism mapper when Mekanism is present.
     *
     * <p>The {@code ingredient} parameter is intentionally typed as {@link Object}; this keeps
     * Mekanism classes out of this class signature and out of the class-loading graph when the
     * mod is absent.</p>
     */
    public static Optional<Conversion> fromMekanismChemical(Object ingredient) {
        if (ingredient == null || !ModIntegrations.isLoaded(ModIntegrations.MEKANISM)) {
            return Optional.empty();
        }
        return MekanismChemicalBridge.map(ingredient);
    }

    /**
     * Stable short hash used for normalised item variants and synthetic recipe identifiers.
     */
    public static String shortHash(String value) {
        Objects.requireNonNull(value, "value");
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash, 0, 4);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private static String variantHash(ItemStack stack) {
        List<String> parts = new ArrayList<>(2);
        String potion = readPotion(stack);
        if (potion != null) {
            parts.add("potion=" + potion);
        }
        String enchantments = readStoredEnchantments(stack);
        if (enchantments != null) {
            parts.add("ench=" + enchantments);
        }
        return parts.isEmpty() ? "" : shortHash(String.join("|", parts));
    }

    private static String readPotion(ItemStack stack) {
        PotionContents contents = stack.get(DataComponents.POTION_CONTENTS);
        if (contents == null || contents.potion().isEmpty()) {
            return null;
        }
        Holder<?> potion = contents.potion().get();
        String id = potion.unwrapKey().map(key -> key.location().toString()).orElse("");
        return id.isEmpty() ? null : id;
    }

    private static String readStoredEnchantments(ItemStack stack) {
        ItemEnchantments enchantments = stack.get(DataComponents.STORED_ENCHANTMENTS);
        if (enchantments == null || enchantments.isEmpty()) {
            return null;
        }
        List<String> entries = new ArrayList<>(enchantments.size());
        for (Holder<Enchantment> enchantment : enchantments.keySet()) {
            String id = enchantment.unwrapKey().map(key -> key.location().toString()).orElse("");
            if (id.isEmpty()) {
                continue;
            }
            entries.add(id + ":" + enchantments.getLevel(enchantment));
        }
        if (entries.isEmpty()) {
            return null;
        }
        Collections.sort(entries);
        return String.join(",", entries);
    }
}
