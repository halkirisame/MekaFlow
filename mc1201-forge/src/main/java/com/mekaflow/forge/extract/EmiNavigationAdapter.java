package com.mekaflow.forge.extract;

import com.mekaflow.core.model.ResourceKey;
import com.mekaflow.core.model.ResourceKind;
import com.mekaflow.forge.ModIntegrations;
import dev.emi.emi.api.EmiApi;
import dev.emi.emi.api.stack.EmiStack;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.List;
import java.util.Optional;

/**
 * EMI-only navigation adapter, loaded lazily after the EMI presence check.
 */
final class EmiNavigationAdapter {

    private EmiNavigationAdapter() {
    }

    static boolean open(ResourceKey resource, boolean recipes) {
        Optional<EmiStack> stack = findStack(resource);
        if (stack.isEmpty()) {
            return false;
        }
        if (recipes) {
            EmiApi.displayRecipes(stack.get());
        } else {
            EmiApi.displayUses(stack.get());
        }
        return true;
    }

    private static Optional<EmiStack> findStack(ResourceKey resource) {
        List<EmiStack> stacks = EmiApi.getIndexStacks();
        if (stacks != null) {
            for (EmiStack candidate : stacks) {
                if (candidate == null || candidate.isEmpty() || candidate.getId() == null) {
                    continue;
                }
                if (!candidate.getId().toString().equals(resource.id())) {
                    continue;
                }
                if (!matchesResource(candidate, resource)) {
                    continue;
                }
                return Optional.of(candidate.copy().setAmount(defaultAmount(resource.kind())));
            }
        }
        return directStack(resource);
    }

    private static Optional<EmiStack> directStack(ResourceKey resource) {
        ResourceLocation id = ResourceLocation.tryParse(resource.id());
        if (id == null) {
            return Optional.empty();
        }
        if (resource.kind() == ResourceKind.ITEM && resource.variantHash().isEmpty()) {
            Item item = ForgeRegistries.ITEMS.getValue(id);
            if (item != null && item != Items.AIR) {
                return Optional.of(EmiStack.of(new ItemStack(item), 1L));
            }
        }
        if (resource.kind() == ResourceKind.FLUID) {
            Fluid fluid = ForgeRegistries.FLUIDS.getValue(id);
            if (fluid != null && fluid != Fluids.EMPTY) {
                return Optional.of(EmiStack.of(fluid, defaultAmount(resource.kind())));
            }
        }
        return Optional.empty();
    }

    private static boolean matchesResource(EmiStack candidate, ResourceKey resource) {
        ItemStack itemStack = candidate.getItemStack();
        if (itemStack != null && !itemStack.isEmpty()) {
            if (resource.kind() != ResourceKind.ITEM) {
                return false;
            }
            return IngredientKeyMapper.fromItemStack(itemStack)
                    .map(c -> c.key().equals(resource))
                    .orElse(false);
        }
        Object key = candidate.getKey();
        if (key instanceof Fluid || key instanceof FluidStack) {
            return resource.kind() == ResourceKind.FLUID;
        }
        if (key instanceof Item) {
            return resource.kind() == ResourceKind.ITEM && resource.variantHash().isEmpty();
        }
        if (ModIntegrations.isLoaded(ModIntegrations.MEKANISM)) {
            Optional<IngredientKeyMapper.Conversion> chemical =
                    IngredientKeyMapper.fromMekanismChemical(key);
            if (chemical.isPresent()) {
                return chemical.get().key().equals(resource);
            }
        }
        return resource.kind() == ResourceKind.CUSTOM;
    }

    private static long defaultAmount(ResourceKind kind) {
        return kind == ResourceKind.ITEM ? 1L : 1000L;
    }
}
