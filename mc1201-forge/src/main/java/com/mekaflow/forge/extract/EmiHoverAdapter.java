package com.mekaflow.forge.extract;

import com.mekaflow.core.model.ResourceKey;
import com.mekaflow.core.model.ResourceKind;
import com.mekaflow.forge.ModIntegrations;
import dev.emi.emi.api.EmiApi;
import dev.emi.emi.api.stack.EmiIngredient;
import dev.emi.emi.api.stack.EmiStack;
import dev.emi.emi.api.stack.EmiStackInteraction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.material.Fluid;
import net.minecraftforge.fluids.FluidStack;

import java.util.List;
import java.util.Optional;

/**
 * EMI-only hover adapter, loaded lazily after {@link ModIntegrations#EMI} is confirmed.
 */
final class EmiHoverAdapter {

    private EmiHoverAdapter() {
    }

    static boolean isSearchFocused() {
        return EmiApi.isSearchFocused();
    }

    static Optional<ResourceKey> hovered(double mouseX, double mouseY) {
        EmiStackInteraction interaction =
                EmiApi.getHoveredStack((int) mouseX, (int) mouseY, true);
        if (interaction == null || interaction.isEmpty()) {
            return Optional.empty();
        }
        EmiIngredient ingredient = interaction.getStack();
        if (ingredient == null || ingredient.isEmpty()) {
            return Optional.empty();
        }
        List<EmiStack> stacks = ingredient.getEmiStacks();
        if (stacks == null) {
            return Optional.empty();
        }
        for (EmiStack stack : stacks) {
            Optional<ResourceKey> mapped = fromStack(stack);
            if (mapped.isPresent()) {
                return mapped;
            }
        }
        return Optional.empty();
    }

    private static Optional<ResourceKey> fromStack(EmiStack stack) {
        if (stack == null || stack.isEmpty()) {
            return Optional.empty();
        }
        ItemStack itemStack = stack.getItemStack();
        if (itemStack != null && !itemStack.isEmpty()) {
            return IngredientKeyMapper.fromItemStack(itemStack)
                    .map(IngredientKeyMapper.Conversion::key);
        }
        Object value = stack.getKey();
        if (value instanceof FluidStack fluidStack) {
            return IngredientKeyMapper.fromFluidStack(fluidStack)
                    .map(IngredientKeyMapper.Conversion::key);
        }
        if (value instanceof Fluid fluid) {
            Optional<IngredientKeyMapper.Conversion> mapped =
                    IngredientKeyMapper.fromFluidStack(new FluidStack(fluid, 1000));
            if (mapped.isPresent()) {
                return Optional.of(mapped.get().key());
            }
        }
        if (ModIntegrations.isLoaded(ModIntegrations.MEKANISM)) {
            Optional<IngredientKeyMapper.Conversion> chemical =
                    IngredientKeyMapper.fromMekanismChemical(value);
            if (chemical.isPresent()) {
                return Optional.of(chemical.get().key());
            }
        }
        ResourceLocation id = stack.getId();
        if (id == null) {
            return Optional.empty();
        }
        String displayName = stack.getName() == null ? id.toString() : stack.getName().getString();
        ResourceKind kind = value instanceof Fluid ? ResourceKind.FLUID : ResourceKind.CUSTOM;
        return Optional.of(new ResourceKey(kind, id.toString(), "", displayName));
    }
}
