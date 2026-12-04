package com.mekaflow.neoforge.client.ui;

import com.mekaflow.core.model.ResourceKey;
import com.mekaflow.core.model.ResourceKind;
import com.mekaflow.neoforge.ModIntegrations;
import com.mekaflow.neoforge.extract.ChemicalIcon;
import com.mekaflow.neoforge.extract.MekanismChemicalBridge;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;
import net.neoforged.neoforge.client.extensions.common.IClientFluidTypeExtensions;
import net.neoforged.neoforge.fluids.FluidStack;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Draws a 16x16 representation of any {@link ResourceKey} with full render-thread caching.
 *
 * <p>Resolved {@link ItemStack}s, fluid/chemical {@link TextureAtlasSprite}s, and fallback badges
 * are cached per {@link ResourceKey} so steady-state frames avoid registry lookups, allocations,
 * and Mekanism reflection calls. The cache automatically invalidates when the block texture atlas
 * instance changes (e.g. on resource pack reload).</p>
 */
public final class ResourceIconRenderer {

    public static final int ICON_SIZE = 16;

    private static final int MAX_CACHE_ENTRIES = 4096;
    private static final Map<ResourceKey, CachedIcon> CACHE = new HashMap<>(512);
    private static final Map<Item, ItemStack> VANILLA_STACK_CACHE = new IdentityHashMap<>(16);
    @Nullable
    private static TextureAtlas cachedAtlas;

    private ResourceIconRenderer() {
    }

    public static void clearCache() {
        CACHE.clear();
        cachedAtlas = null;
    }

    public static void render(GuiGraphics graphics, @Nullable ResourceKey key, int x, int y) {
        render(graphics, key, x, y, 1.0f);
    }

    public static void render(GuiGraphics graphics, @Nullable ResourceKey key, int x, int y, float scale) {
        if (graphics == null || key == null) {
            return;
        }
        CachedIcon icon = resolveCached(key);
        float safeScale = Float.isFinite(scale) && scale > 0.0f ? scale : 1.0f;
        if (safeScale != 1.0f) {
            graphics.pose().pushPose();
            graphics.pose().translate(x, y, 0.0d);
            graphics.pose().scale(safeScale, safeScale, 1.0f);
            icon.render(graphics, 0, 0);
            graphics.pose().popPose();
            return;
        }
        icon.render(graphics, x, y);
    }

    /**
     * Draws a vanilla item icon (such as chest / furnace / redstone for UI tabs) using a cached
     * {@link ItemStack}.
     */
    public static void renderVanillaItem(GuiGraphics graphics, Item item, int x, int y, float scale) {
        if (graphics == null || item == null || item == Items.AIR) {
            return;
        }
        ItemStack stack = VANILLA_STACK_CACHE.computeIfAbsent(item, ItemStack::new);
        if (scale != 1.0f) {
            graphics.pose().pushPose();
            graphics.pose().translate(x, y, 0.0d);
            graphics.pose().scale(scale, scale, 1.0f);
            graphics.renderItem(stack, 0, 0);
            graphics.pose().popPose();
            return;
        }
        graphics.renderItem(stack, x, y);
    }

    private static CachedIcon resolveCached(ResourceKey key) {
        Minecraft minecraft = Minecraft.getInstance();
        TextureAtlas currentAtlas = minecraft == null
                ? null : minecraft.getModelManager().getAtlas(InventoryMenu.BLOCK_ATLAS);
        if (currentAtlas != cachedAtlas) {
            CACHE.clear();
            cachedAtlas = currentAtlas;
        } else if (CACHE.size() >= MAX_CACHE_ENTRIES) {
            CACHE.clear();
        }
        CachedIcon cached = CACHE.get(key);
        if (cached != null) {
            return cached;
        }
        CachedIcon resolved = resolveIcon(key);
        CACHE.put(key, resolved);
        return resolved;
    }

    private static CachedIcon resolveIcon(ResourceKey key) {
        if (key.kind() == ResourceKind.ITEM) {
            CachedIcon itemIcon = resolveItem(key);
            if (itemIcon != null) {
                return itemIcon;
            }
        }
        if (key.kind() == ResourceKind.FLUID) {
            CachedIcon fluidIcon = resolveFluid(key);
            if (fluidIcon != null) {
                return fluidIcon;
            }
        }
        if (key.kind().isFluidLike() && ModIntegrations.isLoaded(ModIntegrations.MEKANISM)) {
            CachedIcon chemicalIcon = resolveChemical(key);
            if (chemicalIcon != null) {
                return chemicalIcon;
            }
        }
        return new BadgeIcon(opaque(kindColor(key.kind())), initial(key));
    }

    @Nullable
    private static CachedIcon resolveItem(ResourceKey key) {
        ResourceLocation id = parse(key.id());
        if (id == null) {
            return null;
        }
        Item item = BuiltInRegistries.ITEM.get(id);
        if (item == Items.AIR) {
            return null;
        }
        return new ItemIcon(new ItemStack(item));
    }

    @Nullable
    private static CachedIcon resolveFluid(ResourceKey key) {
        ResourceLocation id = parse(key.id());
        if (id == null) {
            return null;
        }
        Fluid fluid = BuiltInRegistries.FLUID.get(id);
        if (fluid == null || fluid == Fluids.EMPTY) {
            return null;
        }
        FluidStack stack = new FluidStack(fluid, 1000);
        IClientFluidTypeExtensions extensions = IClientFluidTypeExtensions.of(fluid);
        ResourceLocation texture = extensions.getStillTexture(stack);
        if (texture == null) {
            texture = ResourceLocation.tryParse("minecraft:block/water_still");
        }
        int tint = extensions.getTintColor(stack);
        return createSpriteIcon(texture, tint);
    }

    @Nullable
    private static CachedIcon resolveChemical(ResourceKey key) {
        Optional<ChemicalIcon> icon = MekanismChemicalBridge.iconFor(key);
        if (icon.isEmpty()) {
            return null;
        }
        ChemicalIcon chemical = icon.get();
        if (chemical.texture() != null) {
            return createSpriteIcon(chemical.texture(), chemical.tint());
        }
        return new BadgeIcon(opaque(chemical.tint()), initial(key));
    }

    @Nullable
    private static CachedIcon createSpriteIcon(@Nullable ResourceLocation texture, int argb) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || texture == null) {
            return null;
        }
        TextureAtlasSprite sprite = minecraft.getTextureAtlas(InventoryMenu.BLOCK_ATLAS).apply(texture);
        int color = argb == 0 ? 0xFFFFFFFF : argb;
        return new SpriteIcon(sprite, red(color), green(color), blue(color), alpha(color));
    }

    private static String initial(ResourceKey key) {
        String name = key.displayName();
        if (name == null || name.isBlank()) {
            name = key.id();
        }
        int index = name.indexOf(':');
        if (index >= 0 && index + 1 < name.length()) {
            name = name.substring(index + 1);
        }
        if (name.isBlank()) {
            return "?";
        }
        int codePoint = name.codePointAt(0);
        return new String(Character.toChars(codePoint)).toUpperCase(Locale.ROOT);
    }

    private static int kindColor(ResourceKind kind) {
        return switch (kind) {
            case ITEM -> 0xFF8B8B8B;
            case FLUID -> 0xFF4A7BD0;
            case GAS -> 0xFF3AA33A;
            case INFUSE_TYPE -> 0xFFA04CC0;
            case PIGMENT -> 0xFFC04060;
            case SLURRY -> 0xFFC88A2B;
            case CHEMICAL -> 0xFF2FA8A8;
            case ENERGY -> 0xFFFFAA00;
            case CUSTOM -> 0xFF6F6F6F;
        };
    }

    private static int opaque(int color) {
        return 0xFF000000 | (color & 0x00FFFFFF);
    }

    private static float red(int argb) {
        return ((argb >> 16) & 0xFF) / 255.0f;
    }

    private static float green(int argb) {
        return ((argb >> 8) & 0xFF) / 255.0f;
    }

    private static float blue(int argb) {
        return (argb & 0xFF) / 255.0f;
    }

    private static float alpha(int argb) {
        int value = (argb >>> 24) & 0xFF;
        return value == 0 ? 1.0f : value / 255.0f;
    }

    @Nullable
    private static ResourceLocation parse(String id) {
        return id == null || id.isBlank() ? null : ResourceLocation.tryParse(id);
    }

    private sealed interface CachedIcon permits ItemIcon, SpriteIcon, BadgeIcon {
        void render(GuiGraphics graphics, int x, int y);
    }

    private record ItemIcon(ItemStack stack) implements CachedIcon {
        @Override
        public void render(GuiGraphics graphics, int x, int y) {
            graphics.renderItem(stack, x, y);
        }
    }

    private record SpriteIcon(TextureAtlasSprite sprite, float r, float g, float b, float a)
            implements CachedIcon {
        @Override
        public void render(GuiGraphics graphics, int x, int y) {
            RenderSystem.enableBlend();
            graphics.blit(x, y, 0, ICON_SIZE, ICON_SIZE, sprite, r, g, b, a);
        }
    }

    private record BadgeIcon(int fill, String label) implements CachedIcon {
        @Override
        public void render(GuiGraphics graphics, int x, int y) {
            graphics.fill(x, y, x + ICON_SIZE, y + ICON_SIZE, VanillaGuiStyle.BORDER);
            graphics.fill(x + 1, y + 1, x + ICON_SIZE - 1, y + ICON_SIZE - 1, fill);
            Font font = Minecraft.getInstance().font;
            int textX = x + (ICON_SIZE - font.width(label)) / 2;
            int textY = y + (ICON_SIZE - font.lineHeight) / 2 + 1;
            graphics.drawString(font, label, textX, textY, 0xFFFFFFFF, true);
        }
    }
}
