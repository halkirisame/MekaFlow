package com.mekaflow.neoforge.extract;

import com.mekaflow.core.model.ResourceKey;
import com.mekaflow.core.model.ResourceKind;
import com.mekaflow.neoforge.ModIntegrations;
import mezz.jei.api.ingredients.IIngredientHelper;
import mezz.jei.api.ingredients.IIngredientType;
import mezz.jei.api.ingredients.ITypedIngredient;
import mezz.jei.api.recipe.IFocus;
import mezz.jei.api.recipe.IFocusGroup;
import mezz.jei.api.runtime.IClickableIngredient;
import mezz.jei.api.runtime.IIngredientManager;
import mezz.jei.api.runtime.IJeiRuntime;
import mezz.jei.api.runtime.IRecipesGui;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.fluids.FluidStack;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Optional;

/**
 * JEI-only hover adapter, loaded lazily after {@link ModIntegrations#JEI} is confirmed.
 */
final class JeiHoverAdapter {

    private JeiHoverAdapter() {
    }

    @SuppressWarnings({"deprecation", "removal"})
    static boolean isSearchFocused() {
        IJeiRuntime runtime = JeiPluginBridge.getRuntime();
        return runtime != null && runtime.getIngredientListOverlay().hasKeyboardFocus();
    }

    @SuppressWarnings({"deprecation", "removal"})
    static Optional<ResourceKey> hovered(Screen screen, double mouseX, double mouseY) {
        IJeiRuntime runtime = JeiPluginBridge.getRuntime();
        if (runtime == null) {
            return Optional.empty();
        }
        Optional<ITypedIngredient<?>> ingredient =
                runtime.getIngredientListOverlay().getIngredientUnderMouse();
        if (ingredient.isEmpty()) {
            ingredient = runtime.getBookmarkOverlay().getIngredientUnderMouse();
        }
        if (ingredient.isEmpty() && screen != null) {
            ingredient = runtime.getScreenHelper()
                    .getClickableIngredientUnderMouse(screen, mouseX, mouseY)
                    .findFirst()
                    .map(IClickableIngredient::getTypedIngredient);
        }
        if (ingredient.isEmpty() && screen instanceof IRecipesGui) {
            ingredient = hoveredInRecipesGui(runtime);
        }
        if (ingredient.isPresent()) {
            return fromTypedIngredient(ingredient.get(), runtime);
        }
        if (screen instanceof IRecipesGui) {
            return focusedInRecipesGui(screen);
        }
        return Optional.empty();
    }

    /**
     * Resolves the primary focus ingredient currently displayed by JEI's recipe screen.
     */
    static Optional<ResourceKey> focusedInRecipesGui(Screen screen) {
        if (!(screen instanceof IRecipesGui)) {
            return Optional.empty();
        }
        IJeiRuntime runtime = JeiPluginBridge.getRuntime();
        if (runtime == null) {
            return Optional.empty();
        }
        Optional<IFocusGroup> focusGroup = readRecipesGuiFocuses(screen);
        if (focusGroup.isEmpty() || focusGroup.get().isEmpty()) {
            return Optional.empty();
        }
        List<IFocus<?>> focuses = focusGroup.get().getAllFocuses();
        for (IFocus<?> focus : focuses) {
            if (focus == null) {
                continue;
            }
            Optional<ResourceKey> key = fromTypedIngredient(focus.getTypedValue(), runtime);
            if (key.isPresent()) {
                return key;
            }
        }
        return Optional.empty();
    }

    private static Optional<IFocusGroup> readRecipesGuiFocuses(Screen screen) {
        try {
            Object logic = readField(screen, "logic");
            if (logic == null) {
                return Optional.empty();
            }
            Object state = readField(logic, "state");
            if (state == null) {
                return Optional.empty();
            }
            Method getFocuses = state.getClass().getMethod("getFocuses");
            getFocuses.setAccessible(true);
            Object result = getFocuses.invoke(state);
            if (result instanceof IFocusGroup group) {
                return Optional.of(group);
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            // JEI internal layout changed; gracefully fall back to hover-only resolution.
        }
        return Optional.empty();
    }

    private static Object readField(Object target, String name) throws ReflectiveOperationException {
        Class<?> type = target.getClass();
        while (type != null) {
            try {
                Field field = type.getDeclaredField(name);
                field.setAccessible(true);
                return field.get(target);
            } catch (NoSuchFieldException ignored) {
                type = type.getSuperclass();
            }
        }
        return null;
    }

    @SuppressWarnings({"deprecation", "removal"})
    private static Optional<ITypedIngredient<?>> hoveredInRecipesGui(IJeiRuntime runtime) {
        IRecipesGui recipesGui = runtime.getRecipesGui();
        IIngredientManager manager = runtime.getIngredientManager();
        for (IIngredientType<?> type : manager.getRegisteredIngredientTypes()) {
            Optional<ITypedIngredient<?>> found = typedFromRecipesGui(recipesGui, manager, type);
            if (found.isPresent()) {
                return found;
            }
        }
        return Optional.empty();
    }

    @SuppressWarnings({"deprecation", "removal"})
    private static <V> Optional<ITypedIngredient<?>> typedFromRecipesGui(IRecipesGui recipesGui,
                                                                          IIngredientManager manager,
                                                                          IIngredientType<V> type) {
        Optional<V> value = recipesGui.getIngredientUnderMouse(type);
        if (value.isEmpty()) {
            return Optional.empty();
        }
        return manager.createTypedIngredient(type, value.get()).map(t -> t);
    }

    private static Optional<ResourceKey> fromTypedIngredient(ITypedIngredient<?> typed,
                                                              IJeiRuntime runtime) {
        if (typed == null || typed.getIngredient() == null) {
            return Optional.empty();
        }
        Object value = typed.getIngredient();
        if (value instanceof ItemStack itemStack) {
            return IngredientKeyMapper.fromItemStack(itemStack)
                    .map(IngredientKeyMapper.Conversion::key);
        }
        if (value instanceof FluidStack fluidStack) {
            return IngredientKeyMapper.fromFluidStack(fluidStack)
                    .map(IngredientKeyMapper.Conversion::key);
        }
        if (ModIntegrations.isLoaded(ModIntegrations.MEKANISM)) {
            Optional<IngredientKeyMapper.Conversion> chemical =
                    IngredientKeyMapper.fromMekanismChemical(value);
            if (chemical.isPresent()) {
                return Optional.of(chemical.get().key());
            }
        }
        IIngredientHelper<Object> helper = runtime.getIngredientManager()
                .getIngredientHelper(value);
        ResourceLocation id = helper.getResourceLocation(value);
        if (id == null) {
            return Optional.empty();
        }
        String displayName = helper.getDisplayName(value);
        if (displayName == null || displayName.isBlank()) {
            displayName = id.toString();
        }
        return Optional.of(new ResourceKey(ResourceKind.CUSTOM, id.toString(), "", displayName));
    }
}
