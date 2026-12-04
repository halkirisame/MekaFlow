package com.mekaflow.forge.extract;

import com.mekaflow.forge.MekaFlowForge;
import mezz.jei.api.IModPlugin;
import mezz.jei.api.JeiPlugin;
import mezz.jei.api.runtime.IJeiRuntime;
import net.minecraft.resources.ResourceLocation;

import java.util.Objects;

/**
 * JEI plugin boundary.
 *
 * <p>JEI discovers this class through the {@link JeiPlugin} annotation only when JEI is
 * installed, so the JEI API types referenced here never enter the class-loading graph of a
 * vanilla-only or EMI-only environment.</p>
 */
@JeiPlugin
public final class JeiPluginBridge implements IModPlugin {

    private static final ResourceLocation PLUGIN_UID = Objects.requireNonNull(
            ResourceLocation.tryBuild(MekaFlowForge.MOD_ID, "jei_plugin"),
            "JEI plugin uid"
    );

    private static volatile IJeiRuntime runtime;

    @Override
    public ResourceLocation getPluginUid() {
        return PLUGIN_UID;
    }

    @Override
    public void onRuntimeAvailable(IJeiRuntime jeiRuntime) {
        runtime = jeiRuntime;
        MekaFlowForge.LOGGER.debug("JEI runtime is available; scheduling recipe index rebuild");
        UnifiedRecipeCollector.triggerRebuildAsync();
    }

    @Override
    public void onRuntimeUnavailable() {
        runtime = null;
        MekaFlowForge.LOGGER.debug("JEI runtime became unavailable");
    }

    public static IJeiRuntime getRuntime() {
        return runtime;
    }
}
