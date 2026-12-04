package com.mekaflow.forge.extract;

import com.mekaflow.core.math.BigRational;
import com.mekaflow.core.model.ResourceKey;
import com.mekaflow.core.model.ResourceKind;
import com.mekaflow.forge.ModIntegrations;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.registries.ForgeRegistries;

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
 * <p>Item variants are normalised so that unrelated NBT such as damage, display names and
 * repair costs never causes the same logical resource to split into multiple chart nodes.
 * Only potion contents and stored enchantments participate in the variant hash.</p>
 *
 * <p>Mekanism is optional. The actual chemical conversion lives in
 * {@link MekanismChemicalMapper} and is only touched after the runtime presence check, so
 * loading this class never requires Mekanism to be installed.</p>
 */
public final class IngredientKeyMapper {

    private static final String POTION_TAG = "Potion";
    private static final String STORED_ENCHANTMENTS_TAG = "StoredEnchantments";
    private static final String ENCHANTMENT_ID_TAG = "id";
    private static final String ENCHANTMENT_LEVEL_TAG = "lvl";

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
        ResourceLocation id = ForgeRegistries.ITEMS.getKey(stack.getItem());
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
        ResourceLocation id = ForgeRegistries.FLUIDS.getKey(stack.getFluid());
        if (id == null) {
            return Optional.empty();
        }
        ResourceKey key = new ResourceKey(
                ResourceKind.FLUID,
                id.toString(),
                "",
                stack.getDisplayName().getString()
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
        return MekanismChemicalMapper.map(ingredient);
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
        CompoundTag tag = stack.getTag();
        if (tag == null || tag.isEmpty()) {
            return "";
        }
        List<String> parts = new ArrayList<>(2);
        String potion = readPotion(tag);
        if (potion != null) {
            parts.add("potion=" + potion);
        }
        String enchantments = readStoredEnchantments(tag);
        if (enchantments != null) {
            parts.add("ench=" + enchantments);
        }
        return parts.isEmpty() ? "" : shortHash(String.join("|", parts));
    }

    private static String readPotion(CompoundTag tag) {
        if (!tag.contains(POTION_TAG, Tag.TAG_STRING)) {
            return null;
        }
        String potion = tag.getString(POTION_TAG).trim();
        return potion.isEmpty() ? null : potion;
    }

    private static String readStoredEnchantments(CompoundTag tag) {
        if (!tag.contains(STORED_ENCHANTMENTS_TAG, Tag.TAG_LIST)) {
            return null;
        }
        ListTag list = tag.getList(STORED_ENCHANTMENTS_TAG, Tag.TAG_COMPOUND);
        List<String> entries = new ArrayList<>(list.size());
        for (int index = 0; index < list.size(); index++) {
            CompoundTag enchantment = list.getCompound(index);
            String id = enchantment.getString(ENCHANTMENT_ID_TAG).trim();
            if (id.isEmpty()) {
                continue;
            }
            int level = enchantment.getInt(ENCHANTMENT_LEVEL_TAG);
            entries.add(id + ":" + level);
        }
        if (entries.isEmpty()) {
            return null;
        }
        Collections.sort(entries);
        return String.join(",", entries);
    }
}
