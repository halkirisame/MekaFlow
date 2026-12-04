package com.mekaflow.neoforge.extract;

import com.mekaflow.core.index.RecipeGraphIndex;
import com.mekaflow.core.model.NormalizedRecipe;
import com.mekaflow.neoforge.MekaFlowNeoForge;
import com.mekaflow.neoforge.ModIntegrations;
import com.mojang.logging.LogUtils;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.FMLEnvironment;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Builds the global recipe graph index from EMI and JEI.
 *
 * <p>EMI is collected first because it exposes structured probabilities and backing recipes;
 * JEI is then merged in by {@link RecipeGraphIndex.Builder}, which deduplicates by recipe ID and
 * normalised IO signature and keeps the richer metadata.</p>
 *
 * <p>Slot extraction is dispatched to the client thread because JEI and EMI APIs are client
 * oriented. The extracted immutable recipe list is then normalised and indexed on a daemon
 * worker thread so the client is not blocked by index construction.</p>
 */
public final class UnifiedRecipeCollector {

    public enum BuildState {
        IDLE,
        BUILDING,
        READY
    }

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Object STATE_LOCK = new Object();
    private static final AtomicReference<BuildState> STATE =
            new AtomicReference<>(BuildState.IDLE);
    private static final AtomicInteger RECIPE_COUNT = new AtomicInteger(0);
    private static volatile Runnable indexRebuiltListener;
    private static boolean building;
    private static boolean rebuildRequested;

    private static final ExecutorService CLIENT_DISPATCH_EXECUTOR =
            Executors.newSingleThreadExecutor(runnable -> daemonThread(runnable, "mekaflow-index-dispatch"));
    private static final ExecutorService BUILD_EXECUTOR =
            Executors.newSingleThreadExecutor(runnable -> daemonThread(runnable, "mekaflow-index-build"));

    private UnifiedRecipeCollector() {
    }

    public static BuildState state() {
        return STATE.get();
    }

    public static int recipeCount() {
        return RECIPE_COUNT.get();
    }

    public static void setIndexRebuiltListener(Runnable listener) {
        indexRebuiltListener = listener;
    }

    /**
     * Requests an asynchronous rebuild. Repeated requests while a build is running are collapsed
     * into one follow-up build so a JEI/EMI reload that arrives mid-build is not lost.
     */
    public static void triggerRebuildAsync() {
        if (FMLEnvironment.dist != Dist.CLIENT) {
            return;
        }
        synchronized (STATE_LOCK) {
            if (building) {
                rebuildRequested = true;
                return;
            }
            building = true;
            rebuildRequested = false;
        }
        STATE.set(BuildState.BUILDING);
        try {
            CLIENT_DISPATCH_EXECUTOR.execute(UnifiedRecipeCollector::dispatchClientSnapshot);
        } catch (RejectedExecutionException exception) {
            LOGGER.warn("Unable to schedule a MekaFlow recipe index rebuild", exception);
            finishWithoutSnapshot();
        }
    }

    private static void dispatchClientSnapshot() {
        try {
            ClientScheduler.schedule(UnifiedRecipeCollector::snapshotOnClientThread);
        } catch (RuntimeException | LinkageError exception) {
            LOGGER.warn("Unable to dispatch the MekaFlow client recipe snapshot", exception);
            finishWithoutSnapshot();
        }
    }

    private static void snapshotOnClientThread() {
        List<NormalizedRecipe> recipes;
        try {
            recipes = collectRecipes();
        } catch (RuntimeException | LinkageError exception) {
            LOGGER.warn("MekaFlow recipe snapshot failed; keeping the previous index", exception);
            finishWithoutSnapshot();
            return;
        }
        List<NormalizedRecipe> snapshot = List.copyOf(recipes);
        try {
            BUILD_EXECUTOR.execute(() -> buildIndex(snapshot));
        } catch (RejectedExecutionException exception) {
            LOGGER.warn("Unable to schedule the MekaFlow index build", exception);
            finishWithoutSnapshot();
        }
    }

    private static List<NormalizedRecipe> collectRecipes() {
        List<NormalizedRecipe> recipes = new ArrayList<>();
        if (ModIntegrations.isLoaded(ModIntegrations.EMI)) {
            try {
                recipes.addAll(EmiSourceAdapter.collect());
            } catch (RuntimeException | LinkageError exception) {
                LOGGER.warn("EMI recipe extraction failed", exception);
            }
        }
        if (ModIntegrations.isLoaded(ModIntegrations.JEI)) {
            try {
                recipes.addAll(JeiSourceAdapter.collect());
            } catch (RuntimeException | LinkageError exception) {
                LOGGER.warn("JEI recipe extraction failed", exception);
            }
        }
        return recipes;
    }

    private static void buildIndex(List<NormalizedRecipe> recipes) {
        try {
            RecipeGraphIndex.Builder builder = RecipeGraphIndex.builder();
            builder.addAll(recipes);
            RecipeGraphIndex index = builder.build();
            MekaFlowNeoForge.updateLiveIndex(index);
            RECIPE_COUNT.set(index.recipeCount());
            STATE.set(BuildState.READY);
            LOGGER.info("MekaFlow recipe index rebuilt: {} recipe(s), {} resource(s)",
                    index.recipeCount(), index.resourceCount());
            Runnable listener = indexRebuiltListener;
            if (listener != null) {
                ClientScheduler.schedule(listener);
            }
        } catch (RuntimeException | LinkageError exception) {
            LOGGER.error("Failed to build the MekaFlow recipe index", exception);
            STATE.set(BuildState.IDLE);
        } finally {
            completeBuildAndCheckFollowUp();
        }
    }

    private static void finishWithoutSnapshot() {
        STATE.set(BuildState.IDLE);
        completeBuildAndCheckFollowUp();
    }

    private static void completeBuildAndCheckFollowUp() {
        boolean shouldRestart;
        synchronized (STATE_LOCK) {
            building = false;
            shouldRestart = rebuildRequested;
            rebuildRequested = false;
        }
        if (shouldRestart) {
            triggerRebuildAsync();
        }
    }

    private static Thread daemonThread(Runnable runnable, String name) {
        Thread thread = new Thread(runnable, name);
        thread.setDaemon(true);
        return thread;
    }

    /**
     * Isolates the client-only {@code Minecraft} reference from the main collector class so the
     * latter remains loadable on a dedicated server.
     */
    private static final class ClientScheduler {

        private ClientScheduler() {
        }

        private static void schedule(Runnable task) {
            net.minecraft.client.Minecraft minecraft = net.minecraft.client.Minecraft.getInstance();
            if (minecraft == null) {
                LOGGER.warn("Minecraft client is not ready; skipping the recipe snapshot");
                finishWithoutSnapshot();
                return;
            }
            minecraft.execute(task);
        }
    }
}
