package com.mekaflow.neoforge.extract;

import com.mekaflow.neoforge.MekaFlowNeoForge;
import com.mekaflow.neoforge.ModIntegrations;
import mezz.jei.api.IModPlugin;
import mezz.jei.api.JeiPlugin;
import mezz.jei.api.registration.IAdvancedRegistration;
import mezz.jei.api.runtime.IJeiRuntime;
import net.minecraft.resources.ResourceLocation;

import java.lang.reflect.Method;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * JEI plugin boundary.
 *
 * <p>JEI discovers this class through the {@link JeiPlugin} annotation only when JEI is
 * installed, so the JEI API types referenced here never enter the class-loading graph of a
 * vanilla-only or EMI-only environment.</p>
 *
 * <p>Optimization mods such as JEI/EMI Optimizations can dispatch {@link #onRuntimeAvailable}
 * before deferred plugins finish inserting recipes into JEI's {@code RecipeManager}. When
 * deferred loading is detected we wait until it finishes before building the index, and we also
 * run a lightweight post-build recipe-count check to catch any other late/runtime JEI recipe
 * additions.</p>
 */
@JeiPlugin
public final class JeiPluginBridge implements IModPlugin {

    private static final ResourceLocation PLUGIN_UID = Objects.requireNonNull(
            ResourceLocation.tryBuild(MekaFlowNeoForge.MOD_ID, "jei_plugin"),
            "JEI plugin uid"
    );

    private static final long DEFERRED_POLL_INTERVAL_MS = 250L;
    private static final int MAX_DEFERRED_POLL_ATTEMPTS = 480;
    private static final long INITIAL_SETTLE_DELAY_MS = 3000L;
    private static final long FOLLOWUP_SETTLE_DELAY_MS = 2000L;
    private static final int MAX_SETTLE_CHECKS = 30;

    private static final AtomicLong GENERATION = new AtomicLong(0L);
    private static final ScheduledExecutorService WAITER =
            Executors.newSingleThreadScheduledExecutor(runnable -> {
                Thread thread = new Thread(runnable, "mekaflow-jei-ready-wait");
                thread.setDaemon(true);
                return thread;
            });

    private static volatile IJeiRuntime runtime;

    @Override
    public ResourceLocation getPluginUid() {
        return PLUGIN_UID;
    }

    @Override
    public void registerAdvanced(IAdvancedRegistration registration) {
        registration.addRecipeButtonFactory(JeiRecipeScreenOverlay.buttonFactory());
    }

    @Override
    public void onRuntimeAvailable(IJeiRuntime jeiRuntime) {
        runtime = jeiRuntime;
        JeiSourceAdapter.resetCollectedCount();
        long generation = GENERATION.incrementAndGet();
        if (DeferredJeiProbe.isLoading()) {
            MekaFlowNeoForge.LOGGER.info(
                    "JEI runtime is available while deferred recipe loading is active; "
                            + "waiting for JEI recipes to finish loading");
            scheduleDeferredPoll(generation, 0);
        } else {
            MekaFlowNeoForge.LOGGER.debug("JEI runtime is available; scheduling recipe index rebuild");
            UnifiedRecipeCollector.triggerRebuildAsync();
            scheduleSettleCheck(generation, -1L, 0, INITIAL_SETTLE_DELAY_MS);
        }
    }

    @Override
    public void onRuntimeUnavailable() {
        GENERATION.incrementAndGet();
        runtime = null;
        JeiSourceAdapter.resetCollectedCount();
        MekaFlowNeoForge.LOGGER.debug("JEI runtime became unavailable");
    }

    public static IJeiRuntime getRuntime() {
        return runtime;
    }

    public static boolean isDeferredLoading() {
        return DeferredJeiProbe.isLoading();
    }

    private static void scheduleDeferredPoll(long generation, int attempt) {
        WAITER.schedule(
                () -> checkDeferredLoaded(generation, attempt),
                DEFERRED_POLL_INTERVAL_MS,
                TimeUnit.MILLISECONDS
        );
    }

    private static void checkDeferredLoaded(long generation, int attempt) {
        if (GENERATION.get() != generation || runtime == null) {
            return;
        }
        if (!DeferredJeiProbe.isLoading()) {
            if (UnifiedRecipeCollector.state() != UnifiedRecipeCollector.BuildState.BUILDING) {
                MekaFlowNeoForge.LOGGER.info(
                        "Deferred JEI recipe loading finished; scheduling recipe index rebuild");
                UnifiedRecipeCollector.triggerRebuildAsync();
            }
            scheduleSettleCheck(generation, -1L, 0, INITIAL_SETTLE_DELAY_MS);
            return;
        }
        if (attempt + 1 < MAX_DEFERRED_POLL_ATTEMPTS) {
            scheduleDeferredPoll(generation, attempt + 1);
            return;
        }
        MekaFlowNeoForge.LOGGER.warn(
                "Timed out waiting for deferred JEI recipe loading; building index with current recipes");
        UnifiedRecipeCollector.triggerRebuildAsync();
    }

    private static void scheduleSettleCheck(long generation, long lastObservedCount, int attempt, long delayMs) {
        WAITER.schedule(
                () -> runSettleCheck(generation, lastObservedCount, attempt),
                delayMs,
                TimeUnit.MILLISECONDS
        );
    }

    private static void runSettleCheck(long generation, long lastObservedCount, int attempt) {
        if (GENERATION.get() != generation || runtime == null) {
            return;
        }
        if (DeferredJeiProbe.isLoading()) {
            scheduleDeferredPoll(generation, 0);
            return;
        }
        if (UnifiedRecipeCollector.state() == UnifiedRecipeCollector.BuildState.BUILDING) {
            if (attempt + 1 < MAX_SETTLE_CHECKS) {
                scheduleSettleCheck(generation, lastObservedCount, attempt + 1, FOLLOWUP_SETTLE_DELAY_MS);
            }
            return;
        }
        ClientExecutor.execute(() -> {
            if (GENERATION.get() != generation || runtime == null) {
                return;
            }
            if (UnifiedRecipeCollector.state() == UnifiedRecipeCollector.BuildState.BUILDING) {
                if (attempt + 1 < MAX_SETTLE_CHECKS) {
                    scheduleSettleCheck(generation, lastObservedCount, attempt + 1, FOLLOWUP_SETTLE_DELAY_MS);
                }
                return;
            }
            long collected = JeiSourceAdapter.lastCollectedRawCount();
            long current = JeiSourceAdapter.countRecipes();
            if (current < 0L || collected < 0L || current == collected) {
                return;
            }
            if (current == lastObservedCount || attempt + 1 >= MAX_SETTLE_CHECKS) {
                MekaFlowNeoForge.LOGGER.info(
                        "JEI recipe count changed after index build ({} -> {}); rebuilding MekaFlow recipe index",
                        collected, current);
                UnifiedRecipeCollector.triggerRebuildAsync();
                if (attempt + 1 < MAX_SETTLE_CHECKS) {
                    scheduleSettleCheck(generation, -1L, attempt + 1, INITIAL_SETTLE_DELAY_MS);
                }
                return;
            }
            scheduleSettleCheck(generation, current, attempt + 1, FOLLOWUP_SETTLE_DELAY_MS);
        });
    }

    /**
     * Soft reflective probe for JEI/EMI Optimizations' deferred recipe loader. Never links
     * directly against the mod and degrades silently if the mod is absent or refactored.
     */
    private static final class DeferredJeiProbe {

        private static final String MOD_ID = "jeioptimizations";
        private static final String LOAD_CLASS = "net.feelix.jeioptimizations.jei.Load";

        private static volatile boolean resolved;
        private static volatile Method loadingMethod;

        private DeferredJeiProbe() {
        }

        private static boolean isLoading() {
            Method method = resolve();
            if (method == null) {
                return false;
            }
            try {
                return Boolean.TRUE.equals(method.invoke(null));
            } catch (ReflectiveOperationException | RuntimeException | LinkageError exception) {
                return false;
            }
        }

        private static Method resolve() {
            if (resolved) {
                return loadingMethod;
            }
            if (!ModIntegrations.isLoaded(MOD_ID)) {
                resolved = true;
                return null;
            }
            try {
                Class<?> loadClass = Class.forName(LOAD_CLASS, false, JeiPluginBridge.class.getClassLoader());
                loadingMethod = loadClass.getMethod("loading");
            } catch (ReflectiveOperationException | RuntimeException | LinkageError exception) {
                loadingMethod = null;
            }
            resolved = true;
            return loadingMethod;
        }
    }

    /**
     * Isolates the client-only {@code Minecraft} reference so {@link JeiPluginBridge} stays safe
     * to load on a dedicated server.
     */
    private static final class ClientExecutor {

        private ClientExecutor() {
        }

        private static void execute(Runnable task) {
            net.minecraft.client.Minecraft minecraft = net.minecraft.client.Minecraft.getInstance();
            if (minecraft != null) {
                minecraft.execute(task);
            }
        }
    }
}
