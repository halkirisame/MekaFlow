package com.mekaflow.neoforge.extract;

import com.mekaflow.core.model.ResourceKey;
import com.mekaflow.neoforge.ModIntegrations;
import com.mojang.logging.LogUtils;
import org.slf4j.Logger;

/**
 * Opens JEI or EMI from a chart node.
 *
 * <p>{@code R} displays recipes that produce the resource and {@code U} displays recipes that
 * consume it. EMI is preferred when installed, matching the hover priority; JEI is used as a
 * fallback. Optional viewer API types live in separate adapters that are loaded only after the
 * corresponding {@link ModIntegrations} check.</p>
 */
public final class ViewerNavigationBridge {

    private static final Logger LOGGER = LogUtils.getLogger();

    private ViewerNavigationBridge() {
    }

    public static boolean showRecipes(ResourceKey resource) {
        return navigate(resource, true);
    }

    public static boolean showUses(ResourceKey resource) {
        return navigate(resource, false);
    }

    private static boolean navigate(ResourceKey resource, boolean recipes) {
        if (resource == null) {
            return false;
        }
        if (tryEmi(resource, recipes)) {
            return true;
        }
        return tryJei(resource, recipes);
    }

    private static boolean tryEmi(ResourceKey resource, boolean recipes) {
        if (!ModIntegrations.isLoaded(ModIntegrations.EMI)) {
            return false;
        }
        try {
            return EmiNavigationAdapter.open(resource, recipes);
        } catch (RuntimeException | LinkageError exception) {
            LOGGER.debug("Unable to open the EMI view for {}: {}", resource, exception.getMessage());
            return false;
        }
    }

    private static boolean tryJei(ResourceKey resource, boolean recipes) {
        if (!ModIntegrations.isLoaded(ModIntegrations.JEI)) {
            return false;
        }
        try {
            return JeiNavigationAdapter.open(resource, recipes);
        } catch (RuntimeException | LinkageError exception) {
            LOGGER.debug("Unable to open the JEI view for {}: {}", resource, exception.getMessage());
            return false;
        }
    }
}
