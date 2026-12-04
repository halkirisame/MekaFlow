package com.mekaflow.neoforge.extract;

import com.mekaflow.core.model.ResourceKey;
import com.mekaflow.core.model.ResourceKind;
import com.mekaflow.neoforge.ModIntegrations;
import dev.emi.emi.api.EmiApi;
import dev.emi.emi.api.stack.EmiIngredient;
import dev.emi.emi.api.stack.EmiStack;
import dev.emi.emi.api.stack.EmiStackInteraction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.material.Fluid;
import net.neoforged.neoforge.fluids.FluidStack;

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
            ResourceLocation id = BuiltInRegistries.FLUID.getKey(fluid);
            if (id == null) {
                return Optional.empty();
            }
            String displayName = stack.getName() == null
                    ? id.toString()
                    : stack.getName().getString();
            return Optional.of(new ResourceKey(ResourceKind.FLUID, id.toString(), "", displayName));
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
        return Optional.of(new ResourceKey(ResourceKind.CUSTOM, id.toString(), "", displayName));
    }
}
