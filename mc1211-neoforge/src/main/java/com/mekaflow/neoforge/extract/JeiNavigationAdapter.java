package com.mekaflow.neoforge.extract;

import com.mekaflow.core.model.ResourceKey;
import com.mekaflow.core.model.ResourceKind;
import com.mekaflow.neoforge.ModIntegrations;
import mezz.jei.api.constants.VanillaTypes;
import mezz.jei.api.ingredients.IIngredientHelper;
import mezz.jei.api.ingredients.IIngredientType;
import mezz.jei.api.ingredients.ITypedIngredient;
import mezz.jei.api.neoforge.NeoForgeTypes;
import mezz.jei.api.recipe.IFocus;
import mezz.jei.api.recipe.IFocusFactory;
import mezz.jei.api.recipe.RecipeIngredientRole;
import mezz.jei.api.runtime.IIngredientManager;
import mezz.jei.api.runtime.IJeiRuntime;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;
import net.neoforged.neoforge.fluids.FluidStack;

import java.util.List;
import java.util.Optional;

/**
 * JEI-only navigation adapter, loaded lazily after the JEI presence check.
 */
final class JeiNavigationAdapter {

    private JeiNavigationAdapter() {
    }

    @SuppressWarnings({"deprecation", "removal"})
    static boolean open(ResourceKey resource, boolean recipes) {
        IJeiRuntime runtime = JeiPluginBridge.getRuntime();
        if (runtime == null) {
            return false;
        }
        Optional<ITypedIngredient<?>> typed = findTypedIngredient(runtime, resource);
        if (typed.isEmpty()) {
            return false;
        }
        IFocusFactory focusFactory = runtime.getJeiHelpers().getFocusFactory();
        if (recipes) {
            IFocus<?> focus = focusFactory.createFocus(RecipeIngredientRole.OUTPUT, typed.get());
            runtime.getRecipesGui().show(List.<IFocus<?>>of(focus));
        } else {
            IFocus<?> inputFocus = focusFactory.createFocus(RecipeIngredientRole.INPUT, typed.get());
            IFocus<?> catalystFocus = focusFactory.createFocus(RecipeIngredientRole.CATALYST, typed.get());
            runtime.getRecipesGui().show(List.<IFocus<?>>of(inputFocus, catalystFocus));
        }
        return true;
    }

    @SuppressWarnings({"deprecation", "removal"})
    private static Optional<ITypedIngredient<?>> findTypedIngredient(IJeiRuntime runtime,
                                                                     ResourceKey resource) {
        IIngredientManager manager = runtime.getIngredientManager();
        ResourceLocation id = ResourceLocation.tryParse(resource.id());
        if (id != null && resource.kind() == ResourceKind.ITEM && resource.variantHash().isEmpty()) {
            Item item = BuiltInRegistries.ITEM.get(id);
            if (item != Items.AIR) {
                Optional<ITypedIngredient<ItemStack>> typed =
                        manager.createTypedIngredient(VanillaTypes.ITEM_STACK, new ItemStack(item));
                if (typed.isPresent()) {
                    return Optional.of(typed.get());
                }
            }
        }
        if (id != null && resource.kind() == ResourceKind.FLUID) {
            Fluid fluid = BuiltInRegistries.FLUID.get(id);
            if (fluid != null && fluid != Fluids.EMPTY) {
                Optional<ITypedIngredient<FluidStack>> typed =
                        manager.createTypedIngredient(NeoForgeTypes.FLUID_STACK, new FluidStack(fluid, 1000));
                if (typed.isPresent()) {
                    return Optional.of(typed.get());
                }
            }
        }
        return scanTypedIngredients(manager, resource);
    }

    private static Optional<ITypedIngredient<?>> scanTypedIngredients(IIngredientManager manager,
                                                                      ResourceKey resource) {
        for (IIngredientType<?> type : manager.getRegisteredIngredientTypes()) {
            Class<?> ingredientClass = type.getIngredientClass();
            if (resource.kind() == ResourceKind.ITEM && ingredientClass != ItemStack.class) {
                continue;
            }
            if (resource.kind() == ResourceKind.FLUID && ingredientClass != FluidStack.class) {
                continue;
            }
            if (resource.kind() != ResourceKind.ITEM && ingredientClass == ItemStack.class) {
                continue;
            }
            if (resource.kind() != ResourceKind.FLUID && ingredientClass == FluidStack.class) {
                continue;
            }
            Optional<ITypedIngredient<?>> match = scanType(manager, type, resource);
            if (match.isPresent()) {
                return match;
            }
        }
        return Optional.empty();
    }

    @SuppressWarnings({"deprecation", "removal"})
    private static <V> Optional<ITypedIngredient<?>> scanType(IIngredientManager manager,
                                                              IIngredientType<V> type,
                                                              ResourceKey resource) {
        for (V value : manager.getAllIngredients(type)) {
            if (value == null) {
                continue;
            }
            if (matchesResource(value, resource, manager)) {
                Optional<ITypedIngredient<V>> typed = manager.createTypedIngredient(type, value);
                if (typed.isPresent()) {
                    return Optional.of(typed.get());
                }
            }
        }
        return Optional.empty();
    }

    private static boolean matchesResource(Object value,
                                           ResourceKey resource,
                                           IIngredientManager manager) {
        if (value instanceof ItemStack stack) {
            return IngredientKeyMapper.fromItemStack(stack)
                    .map(c -> c.key().equals(resource))
                    .orElse(false);
        }
        if (value instanceof FluidStack stack) {
            return IngredientKeyMapper.fromFluidStack(stack)
                    .map(c -> c.key().equals(resource))
                    .orElse(false);
        }
        if (ModIntegrations.isLoaded(ModIntegrations.MEKANISM)) {
            Optional<IngredientKeyMapper.Conversion> chemical =
                    IngredientKeyMapper.fromMekanismChemical(value);
            if (chemical.isPresent()) {
                return chemical.get().key().equals(resource);
            }
        }
        if (resource.kind() != ResourceKind.CUSTOM) {
            return false;
        }
        IIngredientHelper<Object> helper = manager.getIngredientHelper(value);
        ResourceLocation id = helper.getResourceLocation(value);
        return id != null && id.toString().equals(resource.id());
    }
}
