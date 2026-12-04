package com.mekaflow.neoforge.extract;

import com.mekaflow.core.model.ResourceKey;
import com.mekaflow.neoforge.ModIntegrations;
import com.mojang.logging.LogUtils;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.world.inventory.Slot;
import org.slf4j.Logger;

import java.util.Optional;

/**
 * Resolves the {@link ResourceKey} under the mouse cursor.
 *
 * <p>EMI is checked first, then JEI, then the vanilla container slot fallback. The optional
 * viewer implementations live in separate adapter classes that are loaded only after
 * {@link ModIntegrations} confirms the mod is present, so this always-loaded class never links
 * against JEI or EMI API types.</p>
 */
public final class ViewerHoverBridge {

    private static final Logger LOGGER = LogUtils.getLogger();

    private ViewerHoverBridge() {
    }

    public static Optional<ResourceKey> getHoveredResource(Screen screen, double mouseX, double mouseY) {
        Optional<ResourceKey> emi = hoveredEmi(mouseX, mouseY);
        if (emi.isPresent()) {
            return emi;
        }
        Optional<ResourceKey> jei = hoveredJei(screen, mouseX, mouseY);
        if (jei.isPresent()) {
            return jei;
        }
        return hoveredVanillaSlot(screen);
    }

    /**
     * True while the JEI ingredient list or the EMI search box owns keyboard input.
     */
    public static boolean isViewerSearchFocused() {
        if (ModIntegrations.isLoaded(ModIntegrations.EMI)) {
            try {
                if (EmiHoverAdapter.isSearchFocused()) {
                    return true;
                }
            } catch (RuntimeException | LinkageError exception) {
                LOGGER.debug("Unable to query the EMI search focus: {}", exception.getMessage());
            }
        }
        if (ModIntegrations.isLoaded(ModIntegrations.JEI)) {
            try {
                if (JeiHoverAdapter.isSearchFocused()) {
                    return true;
                }
            } catch (RuntimeException | LinkageError exception) {
                LOGGER.debug("Unable to query the JEI search focus: {}", exception.getMessage());
            }
        }
        return false;
    }

    private static Optional<ResourceKey> hoveredEmi(double mouseX, double mouseY) {
        if (!ModIntegrations.isLoaded(ModIntegrations.EMI)) {
            return Optional.empty();
        }
        try {
            return EmiHoverAdapter.hovered(mouseX, mouseY);
        } catch (RuntimeException | LinkageError exception) {
            LOGGER.debug("Unable to read the EMI hovered stack: {}", exception.getMessage());
            return Optional.empty();
        }
    }

    private static Optional<ResourceKey> hoveredJei(Screen screen, double mouseX, double mouseY) {
        if (!ModIntegrations.isLoaded(ModIntegrations.JEI)) {
            return Optional.empty();
        }
        try {
            return JeiHoverAdapter.hovered(screen, mouseX, mouseY);
        } catch (RuntimeException | LinkageError exception) {
            LOGGER.debug("Unable to read the JEI hovered ingredient: {}", exception.getMessage());
            return Optional.empty();
        }
    }

    private static Optional<ResourceKey> hoveredVanillaSlot(Screen screen) {
        if (!(screen instanceof AbstractContainerScreen<?> container)) {
            return Optional.empty();
        }
        Slot slot = container.getSlotUnderMouse();
        if (slot == null || !slot.hasItem()) {
            return Optional.empty();
        }
        return IngredientKeyMapper.fromItemStack(slot.getItem())
                .map(IngredientKeyMapper.Conversion::key);
    }
}
